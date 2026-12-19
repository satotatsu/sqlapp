/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.oracle.DialectHolder;
import com.sqlapp.data.db.partition.DefaultRowMovePolicy;
import com.sqlapp.data.db.partition.ExistingPartition;
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.PartitionMaintenance;
import com.sqlapp.data.db.partition.PartitionMaintenanceResult;
import com.sqlapp.data.db.partition.PartitionPlanOptions;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Unit tests for Oracle 18c+ partition maintenance (keys, inspector, DDL
 * factory, planner, and apply support).
 */
class OraclePartitionMaintenanceUnitTest {

	private static final Dialect DIALECT = DialectHolder.oracle19cDialect;

	private static Table dateTable(boolean withMaxValue) {
		Table table = new Table("EVENTS");
		table.setSchemaName("APP");
		table.setDialect(DIALECT);
		table.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.DATETIME).setNotNull(true));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.Range);
		table.getPartitioning().getPartitioningColumns().add("CREATED_AT");
		table.getPartitioning().getPartitions().add(new Partition("EVENTS_P202601")
				.setHighValue("TO_DATE(' 2026-02-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')"));
		table.getPartitioning().getPartitions().add(new Partition("EVENTS_P202602")
				.setHighValue("TO_DATE(' 2026-03-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')"));
		if (withMaxValue) {
			table.getPartitioning().getPartitions().add(new Partition("PMAX").setHighValue("MAXVALUE"));
		}
		return table;
	}

	private static Table timestampTable() {
		Table table = new Table("LOGS");
		table.setSchemaName("APP");
		table.setDialect(DIALECT);
		table.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.TIMESTAMP).setNotNull(true));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.Range);
		table.getPartitioning().getPartitioningColumns().add("CREATED_AT");
		table.getPartitioning().getPartitions()
				.add(new Partition("LOGS_P202601").setHighValue("TIMESTAMP' 2026-02-01 00:00:00'"));
		return table;
	}

	@Test
	void wiresPartitionMaintenanceOnOracle18cAndLaterOnly() {
		assertNull(DialectHolder.oracle12cDialect.createPartitionInspector());
		assertNull(DialectHolder.oracle12cDialect.createPartitionDdlFactory());
		assertNull(DialectHolder.oracle12cDialect.createPartitionApplySupport());

		for (Dialect d : List.of(DialectHolder.oracle18cDialect, DialectHolder.oracle19cDialect,
				DialectHolder.oracle23aiDialect, DialectHolder.oracle26aiDialect)) {
			assertNotNull(d.createPartitionInspector());
			assertNotNull(d.createPartitionDdlFactory());
			assertNotNull(d.createPartitionApplySupport());
		}
	}

	@Test
	void parsesAndFormatsDateAndTimestampKeys() {
		OraclePartitionKeys.Key dateKey = OraclePartitionKeys.recognize(dateTable(false));
		assertEquals("2026-02-01T00:00:00", dateKey
				.toLiteral("TO_DATE(' 2026-02-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')"));
		assertEquals("TO_DATE('2026-04-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')",
				dateKey.toSql(LocalDateTime.of(2026, 4, 1, 0, 0)));
		assertEquals("TO_DATE('2026-04-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')",
				dateKey.toSql(LocalDate.of(2026, 4, 1)));

		OraclePartitionKeys.Key tsKey = OraclePartitionKeys.recognize(timestampTable());
		assertEquals("2026-02-01T00:00:00", tsKey.toLiteral("TIMESTAMP' 2026-02-01 00:00:00'"));
		assertEquals("TIMESTAMP '2026-04-01 00:00:00'", tsKey.toSql(LocalDateTime.of(2026, 4, 1, 0, 0)));

		// Composite and interval partitioning are rejected
		Table composite = dateTable(false);
		composite.getPartitioning().setSubPartitioningType(PartitioningType.Hash);
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> OraclePartitionKeys.recognize(composite));

		Table interval = dateTable(false);
		interval.getPartitioning().getSpecifics().put("INTERVAL", "NUMTOYMINTERVAL(1,'MONTH')");
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> OraclePartitionKeys.recognize(interval));
	}

	@Test
	void inspectorReadsBoundsAndDetectsPendingDetach() {
		Table parent = dateTable(true);
		Table staging = new Table("EVENTS_P202601");
		staging.setSchemaName("APP");
		OraclePartitionInspector inspector = new OraclePartitionInspector();
		List<ExistingPartition> parts = inspector.partitionsOf(parent, List.of(parent, staging));
		assertEquals(3, parts.size());
		assertTrue(parts.get(0).detachPending());
		assertFalse(parts.get(1).detachPending());
		assertTrue(parts.get(2).bound().upper().get(0).kind() == PartitionBoundValue.Kind.MAXVALUE);
	}

	@Test
	void ddlFactoryReusesAlterTableForCreateSplitAndDetach() {
		OraclePartitionDdlFactory factory = new OraclePartitionDdlFactory(DIALECT);
		Table parent = dateTable(false);
		Table newPart = new Table("EVENTS_P202603").setSchemaName("APP");
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-03-01T00:00:00", LocalDateTime.of(2026, 3, 1, 0, 0))),
				List.of(PartitionBoundValue.of("2026-04-01T00:00:00", LocalDateTime.of(2026, 4, 1, 0, 0))), null);

		List<SqlOperation> createOps = factory.createPartition(parent, newPart, bound);
		assertEquals(1, createOps.size());
		assertEquals(SqlType.ADD_PARTITION, createOps.get(0).getSqlType());
		assertEquals(
				"ALTER TABLE APP.EVENTS ADD PARTITION EVENTS_P202603 VALUES LESS THAN"
						+ " (TO_DATE('2026-04-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN'))",
				createOps.get(0).getSqlText());

		List<SqlOperation> splitOps = factory.splitUnboundedPartition(dateTable(true), newPart, bound, "PMAX");
		assertEquals(1, splitOps.size());
		assertEquals(SqlType.ADD_PARTITION, splitOps.get(0).getSqlType());
		assertTrue(splitOps.get(0).getSqlText().contains("SPLIT PARTITION PMAX AT (TO_DATE('2026-04-01 00:00:00'"),
				splitOps.get(0).getSqlText());
		assertTrue(splitOps.get(0).getSqlText().contains("INTO (PARTITION EVENTS_P202603, PARTITION PMAX)"),
				splitOps.get(0).getSqlText());

		Table oldPart = new Table("EVENTS_P202601").setSchemaName("APP");
		List<SqlOperation> detachOps = factory.detachPartition(parent, oldPart, PartitionDdlFactory.DetachMode.NORMAL);
		assertEquals(List.of(SqlType.CREATE, SqlType.DETACH_PARTITION, SqlType.DROP_PARTITION),
				detachOps.stream().map(SqlOperation::getSqlType).toList());
		assertEquals("CREATE TABLE APP.EVENTS_P202601 FOR EXCHANGE WITH TABLE APP.EVENTS",
				detachOps.get(0).getSqlText());
		assertEquals("ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_P202601 WITH TABLE APP.EVENTS_P202601"
				+ " WITH VALIDATION UPDATE INDEXES", detachOps.get(1).getSqlText());
		assertEquals("ALTER TABLE APP.EVENTS DROP PARTITION EVENTS_P202601 UPDATE INDEXES",
				detachOps.get(2).getSqlText());

		assertThrows(IllegalArgumentException.class,
				() -> factory.detachPartition(parent, oldPart, PartitionDdlFactory.DetachMode.CONCURRENTLY));
		assertEquals("DROP TABLE APP.EVENTS_P202601 PURGE", factory.dropTable(oldPart).get(0).getSqlText());
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM APP.EVENTS PARTITION (PMAX) WHERE ROWNUM <= 101)",
				factory.countUnboundedRows(dateTable(true), "PMAX", 101));
	}

	@Test
	void plansAdvanceCreationMaxValueSplitAndDetach() {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("APP");
		schema.setDialect(DIALECT);
		schema.getTables().add(dateTable(false));
		schema.getTables().add(timestampTable());
		catalog.getSchemas().add(schema);

		PartitionPolicy datePolicy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				ZoneOffset.UTC, 1, 1, "EVENTS_P{start:yyyyMM}",
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1));
		PartitionPolicy tsPolicy = new PartitionPolicy("logs-monthly", "APP", "LOGS", PartitionInterval.MONTH,
				ZoneOffset.UTC, 1, null, "LOGS_P{start:yyyyMM}");

		PartitionPlanOptions options = new PartitionPlanOptions(DIALECT, null, Instant.parse("2026-03-15T00:00:00Z"));
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(datePolicy, tsPolicy), options);

		PartitionPolicyResult eventsResult = result.results().get(0);
		assertEquals(PartitionPolicyResult.Status.CHANGES, eventsResult.status(),
				() -> eventsResult.issues().toString());
		assertEquals(List.of("EVENTS_P202603", "EVENTS_P202604"),
				eventsResult.plan().creates().stream().map(p -> p.name()).toList());
		assertEquals(List.of("EVENTS_P202601"), eventsResult.plan().detaches().stream().map(p -> p.name()).toList());

		PartitionPolicyResult logsResult = result.results().get(1);
		assertEquals(PartitionPolicyResult.Status.CHANGES, logsResult.status(), () -> logsResult.issues().toString());
		assertEquals(List.of("LOGS_P202602", "LOGS_P202603", "LOGS_P202604"),
				logsResult.plan().creates().stream().map(p -> p.name()).toList());
	}

	@Test
	void plansSplitOfMaxValuePartitionWhenMoveRowsEnabled() {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("APP");
		schema.setDialect(DIALECT);
		schema.getTables().add(dateTable(true));
		catalog.getSchemas().add(schema);

		PartitionPolicy policy = new PartitionPolicy("events-split", "APP", "EVENTS", PartitionInterval.MONTH,
				ZoneOffset.UTC, 0, null, "EVENTS_P{start:yyyyMM}", null, new DefaultRowMovePolicy(true, 1000L));
		PartitionMaintenanceResult maintenanceResult = PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(DIALECT, null, Instant.parse("2026-03-15T00:00:00Z")));
		PartitionPolicyResult result = maintenanceResult.results().get(0);
		assertEquals(PartitionPolicyResult.Status.CHANGES, result.status(), () -> result.issues().toString());
		assertEquals(1, result.plan().creates().size());
		assertTrue(result.plan().creates().get(0).sql().get(0).getSqlText().contains("SPLIT PARTITION PMAX"));
	}

	@Test
	void classifiesOracleSqlExceptions() {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("resource busy", "61000", 54)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("timeout", "61000", 4021)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancelled", "72000", 1013)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("io error", "08006", 17002)));
		assertEquals(FailureKind.DDL_ERROR, support.classify(new SQLException("invalid", "42000", 14099)));
	}
}
