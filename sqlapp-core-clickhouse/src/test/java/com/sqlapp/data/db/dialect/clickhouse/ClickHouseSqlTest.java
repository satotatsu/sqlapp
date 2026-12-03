/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class ClickHouseSqlTest {
	private final SqlFactoryRegistry registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();

	@Test
	void defaultsToMergeTreeAndUsesNullableTypes() {
		Table table = table();
		table.getColumns().add(new Column("text").setDataType(DataType.VARCHAR));
		String sql = sql(table, SqlType.CREATE);
		assertTrue(sql.contains("`db`.`events`"), sql);
		assertTrue(sql.contains("`id` Int32"), sql);
		assertTrue(sql.contains("Nullable(String)"), sql);
		assertTrue(sql.contains("ENGINE = MergeTree"), sql);
		assertTrue(sql.contains("ORDER BY tuple()"), sql);
	}

	@Test
	void optionalPhysicalDesignUsesSpecifics() {
		Table table = table();
		table.getSpecifics().put("clickhouse.engine", "ReplacingMergeTree(id)");
		table.getSpecifics().put("clickhouse.order_by", "id");
		table.getSpecifics().put("clickhouse.partition_by", "id % 16");
		table.getSpecifics().put("clickhouse.settings", "index_granularity = 8192");
		table.setRemarks("it's\\a table");
		String sql = sql(table, SqlType.CREATE);
		assertTrue(sql.contains("ReplacingMergeTree(id)"), sql);
		assertTrue(sql.contains("PARTITION BY id % 16"), sql);
		assertTrue(sql.contains("ORDER BY id"), sql);
		assertTrue(sql.contains("SETTINGS index_granularity = 8192"), sql);
		assertTrue(sql.contains("COMMENT 'it\\'s\\\\a table'"), sql);
	}

	@Test
	void storedDefinitionSurvivesXmlAndIsAuthoritative() throws Exception {
		String ddl = "CREATE TABLE db.events (id UInt64, INDEX i id TYPE minmax GRANULARITY 1) ENGINE = MergeTree ORDER BY id TTL toDateTime(id) + INTERVAL 1 DAY";
		Table table = table().setDefinition(ddl);
		Column supplemental = new Column("supplemental");
		DialectHolder.defaultDialect.setDbType("Tuple(a UInt64, b String)", null, null, supplemental);
		table.getColumns().add(supplemental);
		Schema schema = new Schema("db");
		schema.setProductName("ClickHouse").setProductMajorVersion(24).setProductMinorVersion(8);
		schema.getTables().add(table);
		Schema restoredSchema = SchemaUtils.readXml(new StringReader(schema.asXml()));
		Table restored = restoredSchema.getTables().get("events");
		assertEquals(ddl, sql(restored, SqlType.CREATE));
		assertEquals("Tuple(a UInt64, b String)", restored.getColumns().get("supplemental").getDataTypeName());
	}

	@Test
	void viewsAndMaterializedViewsRetainCompleteDdl() {
		View view = new View("v");
		view.setDefinition("CREATE VIEW db.v AS SELECT 1 AS n");
		assertEquals("CREATE VIEW db.v AS SELECT 1 AS n", sql(view, SqlType.CREATE));
		Mview mv = new Mview("mv");
		mv.setDefinition("CREATE MATERIALIZED VIEW db.mv TO db.out AS SELECT * FROM db.events");
		assertEquals(String.join("\n", mv.getDefinition()), sql(mv, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new Mview("no_definition"), SqlType.CREATE));
	}

	@Test
	void databaseAndGlobalFunctions() {
		Schema schema = new Schema("db");
		schema.getSpecifics().put("clickhouse.database.engine_full", "Atomic");
		assertTrue(sql(schema, SqlType.CREATE).contains("DATABASE IF NOT EXISTS `db` ENGINE = Atomic"));
		assertEquals("DROP DATABASE `db`", sql(schema, SqlType.DROP));
		Function function = new Function("f");
		function.setSchemaName("db");
		function.getArguments().add(new NamedArgument("x"));
		function.setStatement("x + 1");
		assertEquals("CREATE FUNCTION `f` AS (`x`) -> x + 1", sql(function, SqlType.CREATE));
		assertEquals("DROP FUNCTION `f`", sql(function, SqlType.DROP));
	}

	@Test
	void temporaryTablesUseMemoryAndNoDatabaseQualifier() {
		String sql = sql(table(), SqlType.CREATE_TEMPORARY);
		assertTrue(sql.contains("TEMPORARY TABLE"), sql);
		assertTrue(sql.contains("ENGINE = Memory"), sql);
		assertFalse(sql.contains("`db`."), sql);
		assertEquals("TRUNCATE TEMPORARY TABLE `events`", sql(table(), SqlType.TRUNCATE_TEMPORARY));
	}

	@Test
	void temporaryCreateAndTruncateShareDecoratedNamesWithoutChangingTheModel() {
		registry.getTableOptions().setTemporaryTableNamePrefix(t -> "tmp_`");
		registry.getTableOptions().setTemporaryTableNameSuffix(t -> "_end");
		var table = table();
		var create = sql(table, SqlType.CREATE_TEMPORARY);
		var truncate = sql(table, SqlType.TRUNCATE_TEMPORARY);
		assertTrue(create.contains("`tmp_\\`events_end`"), create);
		assertEquals("TRUNCATE TEMPORARY TABLE `tmp_\\`events_end`", truncate);
		assertFalse(create.contains("`db`."), create);
		assertEquals("events", table.getName());
		assertNotEquals(Table.TableType.Temporary, table.getTableType());
	}

	@Test
	void generatedColumnsAndComments() {
		Table table = table();
		Column computed = new Column("twice").setDataType(DataType.INT).setNullable(false).setFormula("id * 2")
				.setRemarks("generated");
		computed.getSpecifics().put("clickhouse.default_kind", "ALIAS");
		table.getColumns().add(computed);
		assertTrue(sql(table, SqlType.CREATE).contains("ALIAS id * 2"));
		assertTrue(sql(computed, SqlType.SET_COMMENT).contains("COMMENT COLUMN `twice` 'generated'"));
		assertEquals("OPTIMIZE TABLE `db`.`events`", sql(table, SqlType.OPTIMIZE));
	}

	@Test
	void refusesUnsupportedOperationsAndRelationalConstraints() {
		for (SqlType type : List.of(SqlType.MERGE, SqlType.ANALYZE))
			assertThrows(UnsupportedOperationException.class, () -> sql(table(), type), type.toString());
		assertThrows(IllegalArgumentException.class, () -> sql(table(), SqlType.ALTER));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(SqlType.COMMIT));
		Table table = table();
		table.setPrimaryKey(table.getColumns().getFirst());
		assertThrows(IllegalArgumentException.class, () -> sql(table, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new Table("empty"), SqlType.CREATE));
	}

	@Test
	void altersColumnsAndRemovesDefaultsExplicitly() {
		Table before = table();
		before.getColumns().getFirst().setDefaultValue("1");
		Table after = before.clone();
		after.getColumns().getFirst().setDefaultValue(null);
		after.getColumns().add(new Column("added").setDataType(DataType.VARCHAR));
		var operations = registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()), SqlType.ALTER);
		String sql = String.join("\n", operations.stream().map(o -> o.getSqlText()).toList());
		assertTrue(sql.contains("REMOVE DEFAULT"), sql);
		assertTrue(sql.contains("ADD COLUMN `added` Nullable(String) AFTER `id`"), sql);
		assertTrue(sql.contains("MODIFY COLUMN `id` Int32 FIRST"), sql);
	}

	@Test
	void refusesUnknownAlterChangesAndCreatesChecks() {
		Table before = table();
		Table after = before.clone();
		after.getSpecifics().put("clickhouse.order_by", "id");
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()), SqlType.ALTER));
		CheckConstraint check = new CheckConstraint("positive", "id > 0");
		before.getConstraints().add(check);
		assertTrue(sql(before, SqlType.CREATE).contains("CHECK"));
	}

	@Test
	void splitsEscapedStringsAndBacktickNames() {
		var statements = DialectHolder.defaultDialect.createSqlSplitter()
				.parse("SELECT 'it\\'s;a'; SELECT `a\\`;b` FROM t; SELECT 3").stream()
				.filter(s -> !s.getTextType().isComment()).map(s -> s.getText().strip()).filter(s -> !s.isEmpty())
				.toList();
		assertEquals(3, statements.size(), statements.toString());
	}

	private Table table() {
		Table table = new Table("events").setSchemaName("db");
		table.setDialect(DialectHolder.defaultDialect);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
		return table;
	}

	private String sql(Object object, SqlType type) {
		return registry.createSql(object, type).getFirst().getSqlText();
	}
}
