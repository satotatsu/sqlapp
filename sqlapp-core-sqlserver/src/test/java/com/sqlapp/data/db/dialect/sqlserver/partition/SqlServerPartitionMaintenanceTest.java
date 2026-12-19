/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlserver.DialectHolder;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.PartitionMaintenance;
import com.sqlapp.data.db.partition.PartitionMaintenanceResult;
import com.sqlapp.data.db.partition.PartitionPlanIssue;
import com.sqlapp.data.db.partition.PartitionPlanOptions;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.PartitionFunction;
import com.sqlapp.data.schemas.PartitionScheme;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.TableSpace;

class SqlServerPartitionMaintenanceTest {

	private static final Dialect DIALECT = DialectHolder.defaultDialect2017;
	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-03-15T00:00:00Z");
	private static final PartitionPlanOptions OPTIONS = new PartitionPlanOptions(DIALECT, null, NOW);

	@Test
	void enabledFromSqlServer2016Sp1Onward() {
		assertNull(DialectHolder.defaultDialect2014.createPartitionDdlFactory());
		assertNull(DialectHolder.defaultDialect2016.createPartitionDdlFactory());
		assertNull(DialectHolder.defaultDialect2016.createPartitionInspector());
		assertNull(DialectHolder.defaultDialect2016.createPartitionApplySupport());
		for (Dialect d : List.of(DialectHolder.defaultDialect2016Sp1, DialectHolder.defaultDialect2017,
				DialectHolder.defaultDialect2019, DialectHolder.defaultDialect2022, DialectHolder.defaultDialect2025)) {
			assertNotNull(d.createPartitionDdlFactory(), d.toString());
			assertNotNull(d.createPartitionInspector(), d.toString());
			assertNotNull(d.createPartitionApplySupport(), d.toString());
		}
		assertFalse(SqlServerPartitionApplySupport.isAtLeast2016Sp1("13.0.4000.0"));
		assertTrue(SqlServerPartitionApplySupport.isAtLeast2016Sp1("13.0.4001.0"));
		assertTrue(SqlServerPartitionApplySupport.isAtLeast2016Sp1("14.0.1000.169"));
	}

	@Test
	void plansCreationWithNextUsedAndSplitRange() {
		Catalog catalog = catalog(true, List.of("'2026-01-01'", "'2026-02-01'", "'2026-03-01'"), "date", false);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null);
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy), OPTIONS);
		PartitionPolicyResult pr = result.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
		assertEquals(2, pr.plan().creates().size());
		List<SqlOperation> firstOps = pr.plan().creates().get(0).sql();
		assertEquals("ALTER PARTITION SCHEME [ps_orders] NEXT USED [PRIMARY]", firstOps.get(0).getSqlText());
		assertTrue(firstOps.get(1).getSqlText().replace("\r", "").contains("ALTER PARTITION FUNCTION pf_orders()"),
				() -> firstOps.get(1).getSqlText());
		assertTrue(firstOps.get(1).getSqlText().contains("SPLIT RANGE ('2026-04-01')"),
				() -> firstOps.get(1).getSqlText());
		assertEquals(SqlType.ADD_PARTITION, firstOps.get(1).getSqlType());
	}

	@Test
	void respectsFileGroupOverrideInPolicy() {
		Catalog catalog = catalog(true, List.of("'2026-01-01'", "'2026-02-01'", "'2026-03-01'"), "date", false);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				0, null, null, null, null, null, "FG_2026");
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy), OPTIONS);
		List<SqlOperation> ops = result.results().getFirst().plan().creates().getFirst().sql();
		assertEquals("ALTER PARTITION SCHEME [ps_orders] NEXT USED [FG_2026]", ops.get(0).getSqlText());
	}

	@Test
	void refusesRangeLeft() {
		Catalog catalog = catalog(false, List.of("'2026-01-01'", "'2026-02-01'"), "date", false);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				1, null, null);
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy), OPTIONS);
		PartitionPolicyResult pr = result.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, pr.status());
		assertTrue(pr.issues().stream().anyMatch(i -> i.message().contains("RANGE LEFT")),
				() -> pr.issues().toString());
	}

	@Test
	void refusesSharedPartitionFunction() {
		Catalog catalog = catalog(true, List.of("'2026-01-01'", "'2026-02-01'"), "date", false);
		PartitionScheme secondScheme = new PartitionScheme("ps_other");
		secondScheme.setPartitionFunctionName("pf_orders");
		catalog.getPartitionSchemes().add(secondScheme);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				1, null, null);
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy), OPTIONS);
		PartitionPolicyResult pr = result.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, pr.status());
		assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.PARTITION_FUNCTION_SHARED),
				() -> pr.issues().toString());
	}

	@Test
	void refusesSmalldatetimeAndComputedKeys() {
		Catalog smallDt = catalog(true, List.of("'2026-01-01'"), "smalldatetime", false);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				1, null, null);
		PartitionPolicyResult pr1 = PartitionMaintenance.plan(smallDt, List.of(policy), OPTIONS).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, pr1.status());
		assertTrue(pr1.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_KEY));

		Catalog computed = catalog(true, List.of("'2026-01-01'"), "date", true);
		PartitionPolicyResult pr2 = PartitionMaintenance.plan(computed, List.of(policy), OPTIONS).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, pr2.status());
		assertTrue(pr2.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_KEY));
	}

	@Test
	void nonAlignedIndexStopsExpiryOnlyWhileCreationStillRuns() {
		Catalog catalog = catalog(true, List.of("'2025-12-01'", "'2026-01-01'", "'2026-02-01'", "'2026-03-01'"), "date",
				false);
		Table orders = catalog.getSchemas().get("dbo").getTables().get("orders");
		Index nonAligned = new Index("ix_orders_nonaligned");
		nonAligned.getColumns().add(orders.getColumns().get("id"));
		// No partitioning on index -> non-aligned
		orders.getIndexes().add(nonAligned);

		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				1, 1, null, new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1));
		PartitionPolicyResult pr = PartitionMaintenance.plan(catalog, List.of(policy), OPTIONS).results().getFirst();
		assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.NOT_SWITCHABLE),
				() -> pr.issues().toString());
		assertEquals(2, pr.plan().creates().size());
		assertTrue(pr.plan().detaches().isEmpty());
	}

	@Test
	void plansExpiryWithCreateStagingSwitchAndMergeRange() {
		Catalog catalog = catalog(true, List.of("'2025-12-01'", "'2026-01-01'", "'2026-02-01'", "'2026-03-01'"), "date",
				false);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				0, 1, null, new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1));
		PartitionPolicyResult pr = PartitionMaintenance.plan(catalog, List.of(policy), OPTIONS).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
		assertEquals(1, pr.plan().detaches().size());
		List<SqlOperation> ops = pr.plan().detaches().getFirst().sql();
		assertTrue(
				ops.stream()
						.anyMatch(o -> o.getSqlType() == SqlType.CREATE && o.getSqlText().contains("orders_x20251201")),
				() -> ops.toString());
		assertTrue(
				ops.stream()
						.anyMatch(o -> o.getSqlType() == SqlType.DETACH_PARTITION && o.getSqlText()
								.equals("ALTER TABLE [dbo].[orders] SWITCH PARTITION 2 TO [dbo].[orders_x20251201]")),
				() -> ops.toString());
		assertTrue(ops.stream().anyMatch(
				o -> o.getSqlType() == SqlType.DROP_PARTITION && o.getSqlText().contains("MERGE RANGE ('2025-12-01')")),
				() -> ops.toString());
	}

	@Test
	void countsSplitRowsPerBoundWithTop() {
		SqlServerPartitionDdlFactory factory = new SqlServerPartitionDdlFactory(DIALECT);
		Table orders = new Table("orders");
		orders.setSchemaName("dbo");
		PartitionBound b1 = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-03-01", LocalDate.of(2026, 3, 1))),
				List.of(PartitionBoundValue.of("2026-04-01", LocalDate.of(2026, 4, 1))), null);
		String sql = factory.countRows(orders, PartitionKey.column("created_at", LocalDate.class), List.of(b1), 101);
		assertEquals(
				"SELECT (SELECT COUNT(*) FROM (SELECT TOP (101) 1 AS x FROM [dbo].[orders] WHERE [created_at] >= '2026-04-01') s1)",
				sql);
	}

	@Test
	void archiveAndDropTableSql() {
		SqlServerPartitionDdlFactory factory = new SqlServerPartitionDdlFactory(DIALECT);
		Table staging = new Table("orders_x20251201");
		staging.setSchemaName("dbo");
		assertEquals("ALTER SCHEMA [archive] TRANSFER [dbo].[orders_x20251201]",
				factory.archiveTable(staging, "archive").getFirst().getSqlText());
		assertEquals("DROP TABLE [dbo].[orders_x20251201]", factory.dropTable(staging).getFirst().getSqlText());
	}

	private static Catalog catalog(boolean rangeRight, List<String> boundaries, String typeName, boolean computed) {
		Catalog catalog = new Catalog("app");
		catalog.setDialect(DIALECT);
		PartitionFunction fn = new PartitionFunction("pf_orders");
		fn.setBoundaryValueOnRight(rangeRight);
		fn.setDataTypeName(typeName);
		fn.setDataType("date".equals(typeName) ? DataType.DATE : DataType.DATETIME);
		fn.getValues().addAll(boundaries);
		catalog.getPartitionFunctions().add(fn);

		PartitionScheme ps = new PartitionScheme("ps_orders");
		ps.setPartitionFunctionName("pf_orders");
		for (int i = 0; i <= boundaries.size(); i++) {
			ps.getTableSpaces().add(new TableSpace("PRIMARY"));
		}
		catalog.getPartitionSchemes().add(ps);

		Schema dbo = new Schema("dbo");
		Table orders = new Table("orders");
		orders.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		Column created = new Column("created_at")
				.setDataType("date".equals(typeName) ? DataType.DATE : DataType.DATETIME).setDataTypeName(typeName)
				.setNotNull(true);
		if (computed) {
			created.setFormula("CAST(id AS date)");
		}
		orders.getColumns().add(created);
		Partitioning partitioning = new Partitioning();
		partitioning.setPartitionSchemeName("ps_orders");
		partitioning.getPartitioningColumns().add("created_at");
		orders.setPartitioning(partitioning);
		dbo.getTables().add(orders);
		catalog.getSchemas().add(dbo);
		return catalog;
	}
}
