/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseDdlParser;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryConverter;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryCodec;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class ClickHousePhysicalDesignTest {
	@Test
	void schemaAndSyntheticCatalogCreateIncludeTheirContents() {
		Catalog catalog = new Catalog("ClickHouse");
		Schema schema = new Schema("db");
		catalog.getSchemas().add(schema);
		Table table = new Table("events");
		schema.getTables().add(table);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var sql = registry.createSql(catalog, SqlType.CREATE);
		assertEquals(2, sql.size());
		assertEquals("CREATE DATABASE IF NOT EXISTS `db`", sql.getFirst().getSqlText());
		assertTrue(sql.getLast().getSqlText().startsWith("CREATE TABLE "));
		assertTrue(sql.getLast().getSqlText().contains("`db`.`events`"));
		Column nativeColumn = new Column("native");
		DialectHolder.defaultDialect.setDbType("Variant(String, UInt64)", null, null, nativeColumn);
		table.getColumns().add(nativeColumn);
		assertEquals(SqlType.INSERT_ROWS, registry.createSql(table, SqlType.INSERT_ROWS).getFirst().getSqlType());
		assertTrue(registry.createSql(table, SqlType.INSERT).getFirst().getSqlText().contains("SELECT"));
	}

	@Test
	void mutationsRejectMissingLogicalKeysEvenWithPhysicalSortingKeys() {
		Table table = new Table("events").setSchemaName("db");
		table.setDialect(DialectHolder.defaultDialect);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
		table.getColumns().add(new Column("payload").setDataType(DataType.VARCHAR));
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		for (var type : List.of(SqlType.UPDATE, SqlType.DELETE)) {
			assertThrows(com.sqlapp.exceptions.MissingWhereClauseKeyException.class,
					() -> registry.createSql(table, type));
		}
		table.getSpecifics().put("clickhouse.engine", "MergeTree");
		table.getSpecifics().put("clickhouse.sorting_key", "id");
		table.getSpecifics().put("clickhouse.primary_key", "id");
		table.getColumns().get("id").getSpecifics().put("clickhouse.sorting_key", "true");
		for (var type : List.of(SqlType.UPDATE, SqlType.DELETE))
			assertThrows(com.sqlapp.exceptions.MissingWhereClauseKeyException.class,
					() -> registry.createSqlNodes(table, type));
	}

	@Test
	void mutationsRequireKeysAndWaitForEveryReplica() {
		Table table = new Table("events").setSchemaName("db");
		table.setDialect(DialectHolder.defaultDialect);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
		table.getColumns().add(new Column("payload").setDataType(DataType.VARCHAR));
		table.setPrimaryKey(table.getColumns().getFirst());
		Row row = table.newRow();
		row.put("id", 1);
		row.put("payload", "new");
		table.getRows().add(row);
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		String update = registry.createSqlNodes(table, SqlType.UPDATE).getFirst().eval(row).getSql();
		String delete = registry.createSqlNodes(table, SqlType.DELETE).getFirst().eval(row).getSql();
		assertTrue(update.startsWith("ALTER TABLE `db`.`events` UPDATE "), update);
		assertTrue(update.contains("WHERE"), update);
		assertTrue(update.endsWith("SETTINGS mutations_sync = 2"), update);
		assertTrue(delete.startsWith("ALTER TABLE `db`.`events` DELETE"), delete);
		assertTrue(delete.contains("WHERE"), delete);
		table.getColumns().get("payload").getSpecifics().put("clickhouse.sorting_key", "true");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.UPDATE));
		table.getSpecifics().put("clickhouse.engine", "Memory");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.DELETE));
	}

	@Test
	void createsInlineAndStandaloneSkippingIndexes() {
		Table table = new Table("events").setSchemaName("db");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
		Index index = new Index("by_id").setStatement("id");
		index.getSpecifics().put("clickhouse.type", "minmax");
		table.getIndexes().add(index);
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var sql = registry.createSql(table, SqlType.CREATE);
		assertEquals(1, sql.size());
		assertTrue(sql.getFirst().getSqlText().contains("INDEX `by_id` id TYPE minmax GRANULARITY 1"));
		assertEquals("ALTER TABLE `db`.`events` ADD INDEX `by_id` id TYPE minmax GRANULARITY 1",
				registry.createSql(index, SqlType.CREATE).getFirst().getSqlText());
		assertEquals("ALTER TABLE `db`.`events` DROP INDEX `by_id`",
				registry.createSql(index, SqlType.DROP).getFirst().getSqlText());
		index.setUnique(true);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(index, SqlType.CREATE));
	}

	@Test
	void projectionParserKeepsNestedQueriesAndQuotedIdentifiers() {
		String ddl = "CREATE TABLE `paren(t)` (`x` Tuple(a UInt64, b String), `PROJECTION` String DEFAULT 'a,b)', PROJECTION `p\\`x` (SELECT tupleElement(x, 1) AS a, 'comma,)(' AS b ORDER BY a), PROJECTION p2 (SELECT count() GROUP BY x)) ENGINE = MergeTree ORDER BY tuple()";
		var projections = ClickHouseDdlParser.projections(ddl);
		assertEquals(List.of("p`x", "p2"), projections.stream().map(ClickHouseDdlParser.Declaration::name).toList());
		assertTrue(projections.getFirst().body().contains("'comma,)('"));
		assertThrows(IllegalArgumentException.class,
				() -> ClickHouseDdlParser.projections("CREATE TABLE t (x Int8, PROJECTION p (SELECT x)"));
	}

	@Test
	void projectionFactoriesUseTableScopedPhysicalNames() {
		Projection projection = new Projection("events/by_id").setTableName("events").setTableSchemaName("db");
		projection.setStatement("SELECT id ORDER BY id");
		projection.getSpecifics().put("clickhouse.name", "by_id");
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		assertEquals("ALTER TABLE `db`.`events` ADD PROJECTION IF NOT EXISTS `by_id` (SELECT id ORDER BY id)",
				registry.createSql(projection, SqlType.CREATE).getFirst().getSqlText());
		assertEquals("ALTER TABLE `db`.`events` DROP PROJECTION `by_id`",
				registry.createSql(projection, SqlType.DROP).getFirst().getSqlText());
	}

	@Test
	void nativeTextEnvelopePreservesAllBytesAndDoesNotGuessJavaCollections() {
		var converter = new ClickHouseNativeBinaryConverter("Array(String)");
		byte[] text = ClickHouseNativeBinaryCodec.pack("Array(String)", new byte[] { 0, -1, 32 });
		assertArrayEquals(text, (byte[]) converter.convertObject(converter.format(text)));
		assertThrows(IllegalArgumentException.class, () -> converter.format(List.of("a", "b")));
		assertThrows(IllegalArgumentException.class,
				() -> converter.convertObject("sqlapp-clickhouse-rowbinary-v1:!!!"));
		assertThrows(IllegalArgumentException.class,
				() -> new ClickHouseNativeBinaryConverter("Array(UInt64)").convertObject(converter.format(text)));
		Column column = new Column("tags");
		DialectHolder.defaultDialect.setDbType("Array(String)", null, null, column);
		var handler = DialectHolder.defaultDialect.getDbDataType(column).getJdbcTypeHandler();
		assertTrue(handler.readExpression("`tags`", column).contains("formatRow('RowBinary', `tags`)"));
		String write = handler.writeExpression("?", column);
		assertTrue(write.contains("format('RowBinary'"));
		assertEquals(1, write.chars().filter(c -> c == '?').count());
	}
}
