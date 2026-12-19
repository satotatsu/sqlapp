/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.oracle.DialectHolder;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Tests for Oracle schema diff partition membership mapping to EXCHANGE
 * PARTITION.
 */
class OraclePartitionChangesTest {

	private static final Dialect DIALECT = DialectHolder.oracle19cDialect;

	private static Schema schema(String schemaName) {
		Schema schema = new Schema(schemaName);
		schema.setDialect(DIALECT);
		Table events = new Table("EVENTS");
		events.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		events.toPartitioning();
		events.getPartitioning().setPartitioningType(PartitioningType.Range);
		events.getPartitioning().getPartitioningColumns().add("ID");
		events.getPartitioning().getPartitions().add(new Partition("EVENTS_2024_01").setHighValue("100"));
		schema.getTables().add(events);

		Table part = new Table("EVENTS_2024_01");
		part.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		part.setPartitionParent(new Table("EVENTS").setSchemaName(schemaName), null, "100");
		schema.getTables().add(part);
		return schema;
	}

	private static List<String> comparedSql(Schema original, Schema target, Dialect dialect) {
		SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry.createSql(original.diff(target, new DefaultSchemaEqualsHandler().setComparePartitions(true)))
				.stream().map(o -> o.getSqlType() + ": " + o.getSqlText().replace("\r", "")).toList();
	}

	@Test
	void mapsDetachToExchangePartitionBeforeOtherChanges() {
		Schema original = schema("APP");
		Schema target = schema("APP");
		target.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		target.getTables().get("EVENTS").getColumns().add("MEMO", c -> c.setDataType(DataType.VARCHAR).setLength(20));

		List<String> texts = comparedSql(original, target, DIALECT);
		assertEquals(2, texts.size(), texts::toString);
		assertEquals("DETACH_PARTITION: ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_2024_01"
				+ " WITH TABLE APP.EVENTS_2024_01 WITH VALIDATION UPDATE INDEXES", texts.get(0));
		assertTrue(texts.get(1).startsWith("ALTER: ALTER TABLE APP.EVENTS ADD"), texts::toString);
	}

	@Test
	void mapsAttachToExchangePartitionAfterOtherChanges() {
		Schema original = schema("APP");
		original.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		Schema target = schema("APP");
		target.getTables().get("EVENTS").getColumns().add("MEMO", c -> c.setDataType(DataType.VARCHAR).setLength(20));
		target.getTables().get("EVENTS_2024_01").getColumns().add("MEMO",
				c -> c.setDataType(DataType.VARCHAR).setLength(20));

		List<String> texts = comparedSql(original, target, DIALECT);
		assertEquals(3, texts.size(), texts::toString);
		assertEquals("ATTACH_PARTITION: ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_2024_01"
				+ " WITH TABLE APP.EVENTS_2024_01 WITH VALIDATION UPDATE INDEXES", texts.get(texts.size() - 1));
	}

	@Test
	void composesWithAddAndDropPartitionInSchemaDiff() {
		// ATTACH + ADD PARTITION: ADD PARTITION runs before EXCHANGE PARTITION
		Schema attachOriginal = schema("APP");
		Table staging = new Table("EVENTS_2024_02");
		staging.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		attachOriginal.getTables().add(staging);

		Schema attachTarget = schema("APP");
		attachTarget.getTables().get("EVENTS").getPartitioning().getPartitions()
				.add(new Partition("EVENTS_2024_02").setHighValue("200"));
		Table attached = new Table("EVENTS_2024_02");
		attached.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		attached.setPartitionParent(new Table("EVENTS").setSchemaName("APP"), null, "200");
		attachTarget.getTables().add(attached);

		SqlFactoryRegistry registry = DIALECT.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		registry.getTableOptions().setAllowAddPartition(true);
		registry.getTableOptions().setAllowDropPartition(true);

		List<SqlOperation> attachOps = registry.createSql(
				attachOriginal.diff(attachTarget, new DefaultSchemaEqualsHandler().setComparePartitions(true)));
		assertEquals(2, attachOps.size(), () -> attachOps.toString());
		assertTrue(attachOps.get(0).getSqlText().contains("ADD PARTITION EVENTS_2024_02"),
				attachOps.get(0).getSqlText());
		assertEquals(SqlType.ATTACH_PARTITION, attachOps.get(1).getSqlType());
		assertEquals(
				"ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_2024_02"
						+ " WITH TABLE APP.EVENTS_2024_02 WITH VALIDATION UPDATE INDEXES",
				attachOps.get(1).getSqlText());

		// DETACH + DROP PARTITION: EXCHANGE PARTITION runs before DROP PARTITION
		List<SqlOperation> detachOps = registry.createSql(
				attachTarget.diff(attachOriginal, new DefaultSchemaEqualsHandler().setComparePartitions(true)));
		assertEquals(2, detachOps.size(), () -> detachOps.toString());
		assertEquals(SqlType.DETACH_PARTITION, detachOps.get(0).getSqlType());
		assertEquals(
				"ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_2024_02"
						+ " WITH TABLE APP.EVENTS_2024_02 WITH VALIDATION UPDATE INDEXES",
				detachOps.get(0).getSqlText());
		assertTrue(detachOps.get(1).getSqlText().contains("DROP PARTITION EVENTS_2024_02"),
				detachOps.get(1).getSqlText());
	}

	@Test
	void usesUpdateGlobalIndexesWhenParentIsIot() {
		Schema original = schema("APP");
		original.getTables().get("EVENTS").getSpecifics().put("oracle.table.organization", "INDEX");
		Schema target = schema("APP");
		target.getTables().get("EVENTS").getSpecifics().put("oracle.table.organization", "INDEX");
		target.getTables().get("EVENTS_2024_01").setPartitionParent(null);

		List<String> texts = comparedSql(original, target, DIALECT);
		assertEquals(List.of("DETACH_PARTITION: ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_2024_01"
				+ " WITH TABLE APP.EVENTS_2024_01 WITH VALIDATION UPDATE GLOBAL INDEXES"), texts);
	}

	@Test
	void mapsAttachAndDetachForTableDiffAndCatalogDiffIncluding23ai() {
		Schema original = schema("APP");
		Schema target = schema("APP");
		target.getTables().get("EVENTS_2024_01").setPartitionParent(null);

		SqlFactoryRegistry registry = DIALECT.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		List<String> tableDetach = registry
				.createSql(original.getTables().get("EVENTS_2024_01").diff(target.getTables().get("EVENTS_2024_01"),
						new DefaultSchemaEqualsHandler().setComparePartitions(true)))
				.stream().map(o -> o.getSqlType() + ": " + o.getSqlText()).toList();
		assertEquals(List.of("DETACH_PARTITION: ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_2024_01"
				+ " WITH TABLE APP.EVENTS_2024_01 WITH VALIDATION UPDATE INDEXES"), tableDetach);

		Catalog origCatalog = new Catalog();
		origCatalog.getSchemas().add(schema("APP"));
		Catalog targetCatalog = new Catalog();
		Schema targetSchema = schema("APP");
		targetSchema.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		targetCatalog.getSchemas().add(targetSchema);

		SqlFactoryRegistry registry23ai = DialectHolder.oracle23aiDialect.createSqlFactoryRegistry();
		registry23ai.getOptions().setDecorateSchemaName(true);
		List<String> catalogDetach = registry23ai
				.createSql(origCatalog.diff(targetCatalog, new DefaultSchemaEqualsHandler().setComparePartitions(true)))
				.stream().map(o -> o.getSqlType() + ": " + o.getSqlText()).toList();
		assertEquals(List.of("DETACH_PARTITION: ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_2024_01"
				+ " WITH TABLE APP.EVENTS_2024_01 WITH VALIDATION UPDATE INDEXES"), catalogDetach);
	}

	@Test
	void stopsAtChangedBoundOrParentAndSkipsWithWarning() {
		Schema original = schema("APP");
		Schema target = schema("APP");
		target.getTables().get("EVENTS_2024_01").getPartitionParent().setHighValue("200");

		IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
				() -> comparedSql(original, target, DIALECT));
		assertTrue(ex.getMessage().contains("EVENTS_2024_01"), ex.getMessage());
		assertTrue(ex.getMessage().contains("skipPartitionChanges"), ex.getMessage());

		SqlFactoryRegistry registry = DIALECT.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		List<SqlOperation> skipped = registry.createSql(original.diff(target,
				new DefaultSchemaEqualsHandler().setComparePartitions(true).setSkipPartitionChanges(true)));
		assertEquals(1, skipped.size(), () -> skipped.toString());
		assertEquals(SqlType.COMMENT, skipped.get(0).getSqlType());
		assertTrue(skipped.get(0).getSqlText().startsWith("-- WARNING: not applied,"), skipped.get(0).getSqlText());
	}

	@Test
	void leavesPartitionsOutByDefault() {
		Schema original = schema("APP");
		Schema target = schema("APP");
		target.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		target.getTables().get("EVENTS").getColumns().add("MEMO", c -> c.setDataType(DataType.VARCHAR).setLength(20));

		SqlFactoryRegistry registry = DIALECT.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		List<SqlOperation> ops = registry.createSql(original.diff(target, new DefaultSchemaEqualsHandler()));
		assertEquals(1, ops.size(), () -> ops.toString());
		assertEquals(SqlType.ALTER, ops.get(0).getSqlType());
		assertFalse(ops.get(0).getSqlText().contains("EXCHANGE PARTITION"), ops.get(0).getSqlText());
	}

	@Test
	void checksOracleVersionAndQuoting() {
		Schema original = schema("APP");
		Schema target = schema("APP");
		original.setDialect(DialectHolder.defaultDialect);
		target.setDialect(DialectHolder.defaultDialect);
		target.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		assertThrows(IllegalArgumentException.class, () -> comparedSql(original, target, DialectHolder.defaultDialect));

		Schema quotedOriginal = new Schema("app");
		quotedOriginal.setDialect(DIALECT);
		Table part = new Table("Events_2024");
		part.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		part.setPartitionParent(new Table("Events").setSchemaName("app"), null, "100");
		quotedOriginal.getTables().add(part);
		Schema quotedTarget = quotedOriginal.clone();
		quotedTarget.getTables().get("Events_2024").setPartitionParent(null);

		SqlFactoryRegistry registry = DIALECT.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(false);
		List<SqlOperation> ops = registry.createSql(
				quotedOriginal.diff(quotedTarget, new DefaultSchemaEqualsHandler().setComparePartitions(true)));
		assertEquals(1, ops.size(), () -> ops.toString());
		assertEquals(SqlType.DETACH_PARTITION, ops.get(0).getSqlType());
		assertEquals("ALTER TABLE \"Events\" EXCHANGE PARTITION \"Events_2024\""
				+ " WITH TABLE \"Events_2024\" WITH VALIDATION UPDATE INDEXES", ops.get(0).getSqlText());
	}

	@Test
	void validatesExchangePreconditionsWhenParentIsPresent() {
		// Column count mismatch
		Schema countOrig = schema("APP");
		countOrig.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		Schema countTarget = schema("APP");
		countTarget.getTables().get("EVENTS_2024_01").getColumns().add("EXTRA", c -> c.setDataType(DataType.INT));
		IllegalArgumentException countEx = assertThrows(IllegalArgumentException.class,
				() -> comparedSql(countOrig, countTarget, DIALECT));
		assertTrue(countEx.getMessage().contains("column count mismatch"), countEx.getMessage());

		// Column type mismatch
		Schema typeOrig = schema("APP");
		typeOrig.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		Schema typeTarget = schema("APP");
		typeTarget.getTables().get("EVENTS_2024_01").getColumns().get("ID").setDataType(DataType.VARCHAR).setLength(10);
		IllegalArgumentException typeEx = assertThrows(IllegalArgumentException.class,
				() -> comparedSql(typeOrig, typeTarget, DIALECT));
		assertTrue(typeEx.getMessage().contains("column mismatch at position 1"), typeEx.getMessage());

		// Missing partition on parent
		Schema missingPartOrig = schema("APP");
		Table extra = new Table("EVENTS_2024_99");
		extra.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		missingPartOrig.getTables().add(extra);
		Schema missingPartTarget = missingPartOrig.clone();
		missingPartTarget.getTables().get("EVENTS_2024_99").setPartitionParent(new Table("EVENTS").setSchemaName("APP"),
				null, "999");
		IllegalArgumentException missingEx = assertThrows(IllegalArgumentException.class,
				() -> comparedSql(missingPartOrig, missingPartTarget, DIALECT));
		assertTrue(missingEx.getMessage().contains("EVENTS_2024_99") && missingEx.getMessage().contains("to exist"),
				missingEx.getMessage());

		// Non-partitioned parent
		Schema unpartOrig = schema("APP");
		unpartOrig.getTables().get("EVENTS").setPartitioning(null);
		Schema unpartTarget = unpartOrig.clone();
		unpartTarget.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		IllegalArgumentException unpartEx = assertThrows(IllegalArgumentException.class,
				() -> comparedSql(unpartOrig, unpartTarget, DIALECT));
		assertTrue(unpartEx.getMessage().contains("partitioned parent table"), unpartEx.getMessage());

		// Partitioned standalone table
		Schema partMemberOrig = schema("APP");
		partMemberOrig.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		Schema partMemberTarget = schema("APP");
		partMemberTarget.getTables().get("EVENTS_2024_01").toPartitioning();
		IllegalArgumentException memberEx = assertThrows(IllegalArgumentException.class,
				() -> comparedSql(partMemberOrig, partMemberTarget, DIALECT));
		assertTrue(memberEx.getMessage().contains("non-partitioned standalone table"), memberEx.getMessage());
	}

	@Test
	void rebuildsLocalIndexPartitionsAfterAttachExchange() {
		Schema original = schema("APP");
		original.getTables().get("EVENTS_2024_01").setPartitionParent(null);
		var localIndex = original.getTables().get("EVENTS").getIndexes().add("EVENTS_LOCAL_IX",
				original.getTables().get("EVENTS").getColumns().get("ID"));
		localIndex.getSpecifics().put("oracle.index.locality", "LOCAL");
		localIndex.toPartitioning();
		localIndex.getPartitioning().getPartitions().add(new Partition("EVENTS_2024_01").setHighValue("100"));

		Schema target = original.clone();
		target.getTables().get("EVENTS_2024_01").setPartitionParent(new Table("EVENTS").setSchemaName("APP"), null,
				"100");

		List<String> texts = comparedSql(original, target, DIALECT);
		assertEquals(List.of(
				"ATTACH_PARTITION: ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_2024_01"
						+ " WITH TABLE APP.EVENTS_2024_01 WITH VALIDATION UPDATE INDEXES",
				"REBUILD: ALTER INDEX APP.EVENTS_LOCAL_IX REBUILD PARTITION EVENTS_2024_01"), texts);
	}
}
