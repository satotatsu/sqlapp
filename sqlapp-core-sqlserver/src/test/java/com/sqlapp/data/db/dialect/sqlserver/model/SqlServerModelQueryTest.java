/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.model;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Table;

class SqlServerModelQueryTest {
	private final com.sqlapp.data.db.dialect.Dialect dialect = SqlServerDialectResolver.getInstance().getDialect(16, 0);

	@Test
	void stagesCtesUnionsSubqueriesAndTrailingComments() {
		String query = "WITH x AS(SELECT 'FROM' AS [ORDER]) SELECT [ORDER],(SELECT 2) AS n FROM x";
		String staged = SqlServerModelQuery.stage(dialect, query, "[#stage]");
		assertTrue(staged.contains("INSERT INTO [#stage]\nSELECT [ORDER],(SELECT 2) AS n FROM x"));
		assertTrue(SqlServerModelQuery.stage(dialect, "SELECT 1 AS id UNION ALL SELECT 2", "[#stage]")
				.contains("INSERT INTO [#stage]\nSELECT 1 AS id UNION"));
		assertTrue(SqlServerModelQuery.stage(dialect, "SELECT 1 AS id -- trailing", "[#stage]")
				.endsWith("SELECT 1 AS id -- trailing"));
	}

	@Test
	void rejectsWritesAndMultipleStatementsButNotQuotedKeywords() {
		for (String query : java.util.List.of("SELECT 1 INTO target", "SELECT 1; DELETE FROM target",
				"DELETE FROM target", "WITH x AS(SELECT 1 AS id) DELETE FROM target",
				"SELECT 1 AS id DELETE FROM target", "SELECT 1 AS id DROP TABLE target",
				"SELECT 1 AS id SET NOCOUNT ON"))
			assertThrows(IllegalArgumentException.class, () -> SqlServerModelQuery.stage(dialect, query, "[#stage]"));
		assertTrue(
				SqlServerModelQuery.stage(dialect, "SELECT N'INTO' AS [INTO]", "[#stage]").contains("INTO [#stage]"));
	}

	@Test
	void largeBinaryAndUnicodeKeepModernTypes() {
		assertEquals("VARBINARY(MAX)",
				dialect.createSqlBuilder()
						.addTypeDefinition(
								new Column("b").setDataType(DataType.VARBINARY).setLength((long) Integer.MAX_VALUE))
						.toString());
		assertEquals("NVARCHAR(MAX)",
				dialect.createSqlBuilder()
						.addTypeDefinition(
								new Column("s").setDataType(DataType.NVARCHAR).setLength((long) Integer.MAX_VALUE / 2))
						.toString());
	}

	@Test
	void schemaFactoriesCanForceQuoteReservedAndEscapedIdentifiers() {
		var table = new Table("Order").setSchemaName("dbo");
		table.getColumns().add(new Column("a]b").setDataType(DataType.INT));
		com.sqlapp.data.db.sql.SqlFactory<Table> factory = dialect.createSqlFactoryRegistry().getSqlFactory(table,
				SqlType.CREATE);
		factory.getOptions().setForceQuoteNames(true);
		assertTrue(factory.getOptions().clone().isForceQuoteNames());
		String sql = factory.createSql(table).get(0).getSqlText();
		assertTrue(sql.contains("[Order]"), sql);
		assertTrue(sql.contains("[a]]b]"), sql);
	}

	@Test
	void schemaFactoriesGenerateColumnstoreWithNonclusteredKey() {
		var table = new Table("sales").setSchemaName("dbo");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.setPrimaryKey(table.getColumns().get(0));
		table.getConstraints().getPrimaryKeyConstraint().setIndexType(IndexType.BTree);
		table.getIndexes().add("CCI_sales").setIndexType(IndexType.ClusteredColumnStore);
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).stream()
				.map(o -> o.getSqlText()).collect(java.util.stream.Collectors.joining("\n"));
		assertTrue(sql.contains("PRIMARY KEY NONCLUSTERED"), sql);
		assertTrue(sql.contains("CLUSTERED COLUMNSTORE"), sql);
	}
}
