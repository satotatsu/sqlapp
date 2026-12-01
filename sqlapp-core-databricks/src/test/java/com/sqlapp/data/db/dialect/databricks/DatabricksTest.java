/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.databricks.resolver.DatabricksDialectResolver;
import com.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class DatabricksTest {
	private final Databricks dialect = DialectHolder.defaultDialect;

	@Test
	void resolvesServiceAndDoesNotHijackSpark() {
		var resolver = new DatabricksDialectResolver();
		assertSame(dialect, DialectResolver.getInstance().getDialect("Databricks", 3, 0));
		assertSame(dialect, resolver.getDialect("Databricks SQL", 1, 0));
		assertNull(resolver.getDialect("Apache Spark", 3, 5));
		assertNull(resolver.resolveDatabaseMetaData(metadata("Spark", "Spark JDBC", "jdbc:hive2://example")));
		assertSame(dialect,
				resolver.resolveDatabaseMetaData(metadata("Spark", "DatabricksJDBC", "jdbc:hive2://example")));
		assertSame(dialect,
				resolver.resolveDatabaseMetaData(metadata("Apache Spark", "JDBC", "jdbc:databricks://example")));
		assertNull(resolver.resolveDatabaseMetaData(metadata("PostgreSQL", "Databricks", "jdbc:databricks://example")));
		assertTrue(ServiceLoader.load(ProductNameDialectResolver.class).stream()
				.anyMatch(p -> p.type() == DatabricksDialectResolver.class));
	}

	@Test
	void recognizesObservedSparkSqlMetadataOnlyWithDatabricksEvidence() {
		var resolver = new DatabricksDialectResolver();
		assertSame(dialect, DialectResolver.getInstance()
				.getDialect(metadata("SparkSQL", "DatabricksJDBC", "jdbc:databricks://example")));
		assertSame(dialect,
				resolver.resolveDatabaseMetaData(metadata("SparkSQL", "DatabricksJDBC", "jdbc:databricks://example")));
		assertSame(dialect,
				resolver.resolveDatabaseMetaData(metadata("SparkSQL", "DatabricksJDBC", "jdbc:hive2://example")));
		assertSame(dialect,
				resolver.resolveDatabaseMetaData(metadata("SparkSQL", "JDBC", "jdbc:databricks://example")));
		assertNull(resolver.resolveDatabaseMetaData(metadata("SparkSQL", "Spark JDBC", "jdbc:hive2://example")));
		assertNull(resolver.getDialect("SparkSQL", 3, 3));
	}

	@Test
	void propagatesMetadataFailures() {
		var broken = (DatabaseMetaData) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (p, m, a) -> {
					throw new SQLException("not available");
				});
		assertThrows(IllegalStateException.class,
				() -> new DatabricksDialectResolver().resolveDatabaseMetaData(broken));
	}

	@Test
	void quotesIdentifiersAndStringLiterals() {
		assertEquals("`c`.`s`.`a``b`", dialect.getObjectFullName("c", "s", "a`b"));
		assertEquals("'O\\'Brien\\\\path\\n\u6771\u4eac'", dialect.toStringLiteral("O'Brien\\path\n\u6771\u4eac"));
		assertEquals(dialect.toStringLiteral("a'b"), dialect.createSqlBuilder().sqlChar("a'b").toString());
		assertFalse(dialect.isDdlRollbackable());
		assertFalse(dialect.supportsSequence());
	}

	@Test
	void createsManagedDeltaTableFromSharedModel() {
		Table table = new Table("events").setCatalogName("main").setSchemaName("app");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNullable(false));
		table.getColumns().add(new Column("payload").setDataType(DataType.VARCHAR).setLength(100L));
		table.setRemarks("table's comment");
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("CREATE TABLE `main`.`app`.`events`"), sql);
		assertTrue(sql.contains("`id` BIGINT NOT NULL"), sql);
		assertTrue(sql.contains("`payload` STRING"), sql);
		assertTrue(sql.contains("USING DELTA"), sql);
		assertTrue(sql.contains("COMMENT 'table\\'s comment'"), sql);
		assertFalse(sql.contains("STRING("), sql);
	}

	@Test
	void fullDefinitionsSurviveXmlAndTakePrecedence() throws Exception {
		Table table = new Table("native");
		String ddl = "CREATE TABLE main.app.native (id BIGINT GENERATED ALWAYS AS IDENTITY, data STRUCT<MiXeD: ARRAY<INT>>) USING DELTA TBLPROPERTIES ('delta.enableChangeDataFeed'='true')";
		table.setDefinition(ddl);
		table.getColumns().add(new Column("id").setIdentity(true));
		Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		assertEquals(ddl,
				dialect.createSqlFactoryRegistry().createSql(restored, SqlType.CREATE).getFirst().getSqlText());
		View view = new View("v");
		view.setDefinition("CREATE VIEW main.app.v AS SELECT 1 AS id");
		assertEquals(String.join(System.lineSeparator(), view.getDefinition()),
				dialect.createSqlFactoryRegistry().createSql(view, SqlType.CREATE).getFirst().getSqlText());
	}

	@Test
	void rejectsUnrepresentedOptionsAndUnsupportedOperations() {
		Table table = new Table("t");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		var registry = dialect.createSqlFactoryRegistry();
		assertTrue(registry.createSql(table, SqlType.ALTER).isEmpty());
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(new Index("ix"), SqlType.CREATE));
		table.getColumns().getFirst().setIdentity(true);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getColumns().getFirst().setIdentity(false).setDataType(DataType.OTHER).setDataTypeName("ARRAY<INT>");
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("ARRAY<INT>"));
	}

	@Test
	void mapsBaselineTypesWithoutDroppingDecimalScale() {
		for (String name : new String[] { "TINYINT", "SMALLINT", "INT", "BIGINT", "BOOLEAN", "FLOAT", "DOUBLE",
				"STRING", "BINARY", "DATE", "TIMESTAMP", "DECIMAL(38,12)" }) {
			Column column = new Column("c");
			assertTrue(dialect.setDbType(name, null, null, column), name);
			if (name.startsWith("DECIMAL")) {
				assertEquals(38L, column.getLength());
				assertEquals(12, column.getScale());
			}
		}
	}

	@Test
	void splitsRegularAndRawLiteralsWithoutBreakingEmbeddedSemicolons() {
		var parts = dialect.createSqlSplitter()
				.parse("SELECT 'a\\\';b'; SELECT r'path\\'; SELECT `a``;b` FROM main.app.t;");
		assertEquals(3, parts.size());
		assertEquals("SELECT r'path\\'", parts.get(1).getText().strip());
	}

	@Test
	void createsCatalogSchemaAndContentsThroughSharedTraversal() {
		Catalog catalog = new Catalog("main");
		Schema schema = new Schema("app");
		catalog.getSchemas().add(schema);
		Table table = new Table("t");
		schema.getTables().add(table);
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		var sql = dialect.createSqlFactoryRegistry().createSql(catalog, SqlType.CREATE);
		assertEquals(3, sql.size());
		assertEquals("CREATE CATALOG IF NOT EXISTS `main`", sql.get(0).getSqlText());
		assertEquals("CREATE SCHEMA IF NOT EXISTS `main`.`app`", sql.get(1).getSqlText());
		assertTrue(sql.get(2).getSqlText().startsWith("CREATE TABLE `main`.`app`.`t`"));
	}

	@Test
	void rejectsEmptyViewsAndKeepsQualifiedViewQueries() {
		var registry = dialect.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(new View("v"), SqlType.CREATE));
		View view = new View("v");
		view.setCatalogName("main").setSchemaName("app").setStatement("SELECT 1 AS id");
		String sql = registry.createSql(view, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.startsWith("CREATE VIEW `main`.`app`.`v`"), sql);
		assertTrue(sql.contains("SELECT 1 AS id"));
	}

	@Test
	void literalsAndInsertTemplatesDoNotGuessNativeValues() {
		Column text = new Column("payload").setDataType(DataType.VARCHAR);
		assertEquals(dialect.toStringLiteral("O'Brien\\file"), dialect.getSqlValueDefinition(text, "O'Brien\\file"));
		Table table = new Table("t").setCatalogName("main").setSchemaName("app");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		var registry = dialect.createSqlFactoryRegistry();
		assertTrue(registry.createSql(table, SqlType.INSERT).getFirst().getSqlText().contains("`main`.`app`.`t`"));
		assertTrue(registry.createSql(table, SqlType.INSERT_ROWS).getFirst().getSqlText().contains("VALUES"));
		table.getColumns().getFirst().setDataType(DataType.OTHER).setDataTypeName("UNSUPPORTED_NATIVE_TYPE");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.INSERT));
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.INSERT_ROWS));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.getSqlValueDefinition(table.getColumns().getFirst(), "[1]"));
	}

	private DatabaseMetaData metadata(String product, String driver, String url) {
		return (DatabaseMetaData) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (p, m, a) -> switch (m.getName()) {
				case "getConnection" -> null;
				case "getDatabaseProductName" -> product;
				case "getDriverName" -> driver;
				case "getURL" -> url;
				default -> throw new AssertionError(m.getName());
				});
	}
}
