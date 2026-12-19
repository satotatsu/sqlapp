/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import static com.sqlapp.data.db.dialect.hirdb.FakeJdbc.row;
import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.hirdb.metadata.*;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBMetadataTest {
	private final AtomicInteger calls = new AtomicInteger();
	private final List<String> queries = new ArrayList<>();

	private HiRDBIndexReader indexReader() {
		var reader = new HiRDBIndexReader(DialectHolder.defaultDialect);
		reader.setReaderOptions(new com.sqlapp.data.db.metadata.ReaderOptions());
		return reader;
	}

	private Connection connection(List<Map<String, Object>> rows) {
		return FakeJdbc.connection(calls, queries, sql -> rows);
	}

	private Map<String, Object> index(String schema, String table, String name, String column, String primary,
			String order) {
		return row("TABLE_SCHEMA", schema, "TABLE_NAME", table, "INDEX_NAME", name, "COLUMN_NAME", column,
				"PRIMARY_KEY", primary, "UNIQUE_TYPE", "U", "RDAREA_NAME", "INDEX01", "CLUSTER_KEY", "N",
				"INDEX_TYPE_NAME", null, "EXCEPT_VALUES", "N", "ASC_DESC", order, "COLUMN_COUNT", 1, "INDEX_ORDER", 1);
	}

	@Test
	void readsPartialXmlPathsInOneAdditionalQueryAcrossTables() {
		var first = index("A", "T", "IX", "DOC", null, "A");
		first.put("N_PARTIAL_STRUCTURE_PATHS", 1);
		first.put("USING_UNIQUE_TAG", "Y");
		var second = index("A", "U", "IY", "DOC", null, "D");
		second.put("N_PARTIAL_STRUCTURE_PATHS", 1);
		var connection = FakeJdbc.connection(calls, queries, sql -> sql.contains("SQL_INDEX_XMLINF") ? List.of(
				row("TABLE_SCHEMA", "A", "TABLE_NAME", "T", "INDEX_NAME", "IX", "PARTIAL_STRUCTURE_PATH_ORDER", 1,
						"PARTIAL_STRUCTURE_PATH", "/r/@id", "DATA_TYPE", "INTEGER", "DATA_LENGTH", null),
				row("TABLE_SCHEMA", "A", "TABLE_NAME", "U", "INDEX_NAME", "IY", "PARTIAL_STRUCTURE_PATH_ORDER", 1,
						"PARTIAL_STRUCTURE_PATH", "/r/value", "DATA_TYPE", "DECIMAL", "DATA_LENGTH", "(10, 2)"))
				: List.of(first, second));
		var indexes = indexReader().getAll(connection);
		assertEquals(2, calls.get());
		assertEquals(2, indexes.size());
		assertEquals(IndexType.Xml, indexes.getFirst().getIndexType());
		assertEquals("/r/@id", indexes.getFirst().getSpecifics().get("hirdb.PARTIAL_PATH"));
		assertEquals("DECIMAL(10,2)", indexes.getLast().getSpecifics().get("hirdb.PARTIAL_TYPE"));
		assertEquals(Order.Desc, indexes.getLast().getColumns().getFirst().getOrder());
		for (var index : indexes)
			assertTrue(DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(index, SqlType.CREATE)
					.getFirst().getSqlText().contains("KEY "));
	}

	@Test
	void readsClusterAndPrimaryClusterKeysWithoutExtraQueries() {
		var cluster = index("A", "T", "(CLUSTER1)", "C", null, "D");
		cluster.put("CLUSTER_KEY", "Y");
		var primary = index("A", "P", "(CLUSTER2)", "ID", "Y", "A");
		primary.put("CLUSTER_KEY", "Y");
		var indexes = indexReader().getAll(connection(List.of(cluster, primary)));
		assertEquals(1, calls.get());
		assertEquals(1, indexes.size());
		assertEquals(IndexType.Clustered, indexes.getFirst().getIndexType());
		assertEquals(Order.Desc, indexes.getFirst().getColumns().getFirst().getOrder());
		var keys = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader()
				.getUniqueConstraintReader().getAll(connection(List.of(cluster, primary)));
		assertEquals(2, calls.get());
		assertEquals(1, keys.size());
		assertEquals(IndexType.Clustered, keys.getFirst().getIndexType());
	}

	@Test
	void batchesIndexMetadataAcrossTablesAndSchemas() {
		List<Map<String, Object>> rows = List.of(index("A", "T", "IX", "C", null, "A"),
				index("A", "T", "IX", "D", null, "D"), index("B", "T", "IX", "X", null, "A"));
		rows.get(0).put("COLUMN_COUNT", 2);
		rows.get(1).put("COLUMN_COUNT", 2);
		rows.get(1).put("INDEX_ORDER", 2);
		var reader = indexReader();
		var indexes = reader.getAll(connection(rows));
		assertEquals(1, calls.get());
		assertEquals(2, indexes.size());
		assertEquals(2, indexes.get(0).getColumns().size());
		assertEquals(Order.Desc, indexes.get(0).getColumns().get(1).getOrder());
		assertEquals("B", indexes.get(1).getSchemaName());
		assertTrue(queries.getFirst().contains("JOIN MASTER.SQL_INDEX_COLINF"));
	}

	@Test
	void readsPrimaryKeysInIndexOrderWithoutDuplicateIndexes() {
		var rows = List.of(index("A", "T", "PK_T", "C", "Y", "A"), index("A", "T", "PK_T", "D", "Y", "D"));
		rows.get(0).put("COLUMN_COUNT", 2);
		rows.get(1).put("COLUMN_COUNT", 2);
		rows.get(1).put("INDEX_ORDER", 2);
		var keys = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader()
				.getUniqueConstraintReader().getAll(connection(rows));
		assertEquals(1, calls.get());
		assertEquals(1, keys.size());
		assertTrue(keys.getFirst().isPrimaryKey());
		assertEquals(2, keys.getFirst().getColumns().size());
		assertTrue(indexReader().getAll(connection(rows)).isEmpty());
	}

	@Test
	void preservesViewFragmentBoundaryWhitespaceAndCompleteDdl() {
		var rows = List.of(
				row("VIEW_SCHEMA", "A", "VIEW_NAME", "V", "SOURCE_ORDER", 1, "VIEW_DEFINITION",
						"CREATE VIEW A.V(X) AS SELECT "),
				row("VIEW_SCHEMA", "A", "VIEW_NAME", "V", "SOURCE_ORDER", 2, "VIEW_DEFINITION", "C FROM A.T"));
		View view = (View) DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getViewReader()
				.getAll(connection(rows)).getFirst();
		assertEquals(1, calls.get());
		assertEquals(List.of("CREATE VIEW A.V(X) AS SELECT C FROM A.T"), view.getDefinition());
		assertEquals(view.getDefinition().getFirst(), DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(view, SqlType.CREATE).getFirst().getSqlText());
	}

	@Test
	void rejectsMissingViewFragment() {
		assertThrows(RuntimeException.class,
				() -> DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getViewReader()
						.getAll(connection(List.of(row("VIEW_SCHEMA", "A", "VIEW_NAME", "V", "SOURCE_ORDER", 2,
								"VIEW_DEFINITION", "SELECT C FROM T")))));
	}

	@Test
	void readsForeignKeyQuotedColumnListsAndRules() {
		var rows = List.of(row("CONSTRAINT_NAME", "FK", "TABLE_SCHEMA", "A", "TABLE_NAME", "CHILD", "R_OWNER", "B",
				"R_TABLE_NAME", "PARENT", "COLUMN_NAME", "\"a,b\",\"c\"", "R_COLUMN_NAME", "\"x\",\"y\"",
				"COLUMN_COUNT", 2, "DELETE_RULE", "CASCADE", "UPDATE_RULE", "RESTRICT", "CHECK_PEND", null));
		var keys = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader()
				.getForeignKeyConstraintReader().getAll(connection(rows));
		assertEquals(1, calls.get());
		assertEquals(1, keys.size());
		assertEquals("a,b", keys.getFirst().getColumns().getFirst().getName());
		assertEquals(CascadeRule.Cascade, keys.getFirst().getDeleteRule());
		assertEquals("B", keys.getFirst().getRelatedTableSchemaName());
		Catalog catalog = new Catalog();
		Schema a = new Schema("A"), b = new Schema("B");
		catalog.getSchemas().add(a);
		catalog.getSchemas().add(b);
		Table parent = new Table("PARENT"), child = new Table("CHILD");
		b.getTables().add(parent);
		a.getTables().add(child);
		parent.getColumns().add(new Column("x").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		parent.getColumns().add(new Column("y").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		child.getColumns().add(new Column("a,b").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		child.getColumns().add(new Column("c").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		UniqueConstraint primary = new UniqueConstraint("PK").setPrimaryKey(true);
		primary.getColumns().add("x");
		primary.getColumns().add("y");
		parent.getConstraints().add(primary);
		child.getConstraints().add(keys.getFirst());
		String ddl = DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(child, SqlType.CREATE).getFirst()
				.getSqlText();
		assertTrue(ddl.contains("REFERENCES B.PARENT ON DELETE CASCADE ON UPDATE RESTRICT"), ddl);
		var unqualified = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		unqualified.getOptions().setDecorateSchemaName(false);
		assertTrue(unqualified.createSql(child, SqlType.CREATE).getFirst().getSqlText().contains("REFERENCES B.PARENT"),
				"Cross-schema targets must remain qualified when owner qualification is disabled");
	}

	@Test
	void refusesToSilentlyLoseCheckConstraints() {
		var rows = List.of(row("TABLE_SCHEMA", "A", "TABLE_NAME", "T", "TABLE_COMMENT", null, "RDAREA_NAME", "DATA01",
				"N_CHECK", 1));
		assertThrows(RuntimeException.class, () -> DialectHolder.defaultDialect.getCatalogReader().getSchemaReader()
				.getTableReader().getAll(connection(rows)));
	}

	@Test
	void resolvesXmlAbstractColumnsInOneAdditionalQueryAcrossTables() {
		var typeRows = List.of(
				row("TABLE_SCHEMA", "A", "TABLE_NAME", "T", "COLUMN_NAME", "DOC", "UDT_OWNER", "MASTER", "UDT_NAME",
						"XML", "PLUGIN_DESCRIPTION", null),
				row("TABLE_SCHEMA", "A", "TABLE_NAME", "U", "COLUMN_NAME", "DOC", "UDT_OWNER", "MASTER", "UDT_NAME",
						"XML", "PLUGIN_DESCRIPTION", null));
		var base = FakeJdbc.connection(calls, queries, sql -> typeRows);
		var metadata = FakeJdbc.proxy(java.sql.DatabaseMetaData.class, (proxy, method, args) -> {
			if (method.getName().equals("getColumns")) {
				calls.incrementAndGet();
				return FakeJdbc.rows(List.of(column("A", "T", "DOC", "ADT", java.sql.Types.OTHER, 0),
						column("A", "U", "DOC", "ADT", java.sql.Types.OTHER, 0)));
			}
			return method.invoke(FakeJdbc.metadata("HiRDB", "10.00"), args);
		});
		var connection = FakeJdbc.proxy(Connection.class,
				(proxy, method, args) -> method.getName().equals("getMetaData") ? metadata : method.invoke(base, args));
		var reader = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader()
				.getColumnReader();
		var context = new com.sqlapp.data.parameter.ParametersContext();
		context.put("schemaName", "A");
		context.put("tableName", List.of("T", "U"));
		var columns = reader.getAll(connection, context);
		assertEquals(2, calls.get());
		assertEquals(1, queries.size());
		assertEquals(2, columns.size());
		for (var column : columns) {
			assertEquals(com.sqlapp.data.db.datatype.DataType.SQLXML, column.getDataType());
			assertNull(column.getLength());
		}
		typeRows.getFirst().put("UDT_NAME", "OTHER_TYPE");
		assertThrows(RuntimeException.class, () -> reader.getAll(connection, context));
		var generic = typeRows.getFirst();
		generic.put("PLUGIN_TYPE_NAME", "OTHER_TYPE");
		generic.put("PLUGIN_DESCRIPTION", "OPT='value'");
		generic.put("UDT_LOB_COUNT", 0);
		generic.put("UDT_LARGE_BINARY_COUNT", 0);
		generic.put("UDT_ADT_COUNT", 0);
		calls.set(0);
		var pluginColumns = reader.getAll(connection, context);
		assertEquals(2, calls.get(), "Generic plugin lookup must stay set-based");
		var plugin = pluginColumns.stream().filter(c -> "T".equals(c.getTableName())).findFirst().orElseThrow();
		assertEquals(com.sqlapp.data.db.datatype.DataType.OTHER, plugin.getDataType());
		assertEquals("Y", plugin.getSpecifics().get("hirdb.PLUGIN_TYPE"));
		assertEquals("OPT='value'", plugin.getSpecifics().get("hirdb.PLUGIN_DESCRIPTION"));
	}

	@Test
	void readsColumnsInOneJdbcCallAndNormalizesTimestampSize() {
		var metadata = FakeJdbc.proxy(java.sql.DatabaseMetaData.class, (proxy, method, args) -> {
			if (method.getName().equals("getColumns")) {
				assertNull(args[2], "A multiple-table selection must not narrow the JDBC query to its first table");
				calls.incrementAndGet();
				return FakeJdbc.rows(List.of(column("A", "T", "TS", "TIMESTAMP", java.sql.Types.TIMESTAMP, 26),
						column("B", "U", "TEXT", "MVARCHAR", java.sql.Types.VARCHAR, 100)));
			}
			return switch (method.getName()) {
			case "getDatabaseProductName" -> "HiRDB";
			case "getDatabaseProductVersion" -> "10.08";
			case "getDatabaseMajorVersion" -> 10;
			case "getDatabaseMinorVersion" -> 8;
			default -> FakeJdbc.fallback(method.getReturnType());
			};
		});
		var base = FakeJdbc.connection(calls, queries, sql -> List.of());
		var connection = FakeJdbc.proxy(Connection.class,
				(proxy, method, args) -> method.getName().equals("getMetaData") ? metadata : method.invoke(base, args));
		var reader = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader()
				.getColumnReader();
		var context = new com.sqlapp.data.parameter.ParametersContext();
		context.put("tableName", List.of("T", "U"));
		var columns = reader.getAll(connection, context);
		assertEquals(2, calls.get());
		assertEquals(2, columns.size());
		assertEquals(6L, columns.getFirst().getLength());
		assertEquals("MVARCHAR", columns.get(1).getDataTypeName());
		assertEquals("B", columns.get(1).getSchemaName());
	}

	@Test
	void enrichesNativeColumnAttributesInOneQueryAndRejectsUnresolvedGeneratedFlags() {
		var jdbc = column("A", "T", "D", "DATE", java.sql.Types.DATE, 10);
		jdbc.put("IS_GENERATEDCOLUMN", "YES");
		jdbc.put("COLUMN_DEF", "CURRENT_DATE");
		var nativeRow = row("TABLE_SCHEMA", "A", "TABLE_NAME", "T", "COLUMN_NAME", "D", "DEFAULT_COLUMN", "Y",
				"SYSTEM_GENERATED", "Y");
		var base = FakeJdbc.connection(calls, queries, sql -> List.of(nativeRow));
		var metadata = FakeJdbc.proxy(java.sql.DatabaseMetaData.class, (proxy, method, args) -> {
			if (method.getName().equals("getColumns")) {
				calls.incrementAndGet();
				return FakeJdbc.rows(List.of(jdbc));
			}
			return method.invoke(FakeJdbc.metadata("HiRDB", "10-00"), args);
		});
		var connection = FakeJdbc.proxy(Connection.class,
				(proxy, method, args) -> method.getName().equals("getMetaData") ? metadata : method.invoke(base, args));
		var reader = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader()
				.getColumnReader();
		var actual = reader.getAll(connection).getFirst();
		assertEquals(2, calls.get());
		assertNull(actual.getDefaultValue());
		assertFalse(actual.isIdentity());
		assertTrue(queries.getFirst().contains("LEFT JOIN MASTER.SQL_DIV_COLUMN"));
		nativeRow.remove("SYSTEM_GENERATED");
		assertThrows(RuntimeException.class, () -> reader.getAll(connection));
	}

	private Map<String, Object> column(String schema, String table, String name, String nativeType, int jdbcType,
			int size) {
		return row("COLUMN_NAME", name, "TYPE_NAME", nativeType, "DATA_TYPE", jdbcType, "COLUMN_SIZE", size,
				"DECIMAL_DIGITS", 0, "NULLABLE", java.sql.DatabaseMetaData.columnNullable, "IS_AUTOINCREMENT", "NO",
				"TABLE_CAT", null, "TABLE_SCHEM", schema, "TABLE_NAME", table, "COLUMN_DEF", null, "REMARKS", null,
				"CHAR_OCTET_LENGTH", size, "IS_GENERATEDCOLUMN", "NO");
	}

	@Test
	void assemblesMultipleCompleteTablesWithoutPerTableQueries() {
		var data = List.of(
				row("TABLE_SCHEMA", "A", "TABLE_NAME", "T", "TABLE_COMMENT", "table T", "RDAREA_NAME", "DATA01",
						"N_CHECK", 0, "FIX_TABLE", "N", "DCOLUMN_NAME", null, "SHARED", null),
				row("TABLE_SCHEMA", "A", "TABLE_NAME", "U", "TABLE_COMMENT", "table U", "RDAREA_NAME", "DATA01",
						"N_CHECK", 1, "FIX_TABLE", "N", "DCOLUMN_NAME", null, "SHARED", null));
		var includeChecks = new java.util.concurrent.atomic.AtomicBoolean(true);
		var base = FakeJdbc.connection(calls, queries, sql -> {
			if (sql.contains("MASTER.SQL_TABLES") && !sql.contains("MASTER.SQL_INDEXES"))
				return data;
			if (sql.contains("MASTER.SQL_INDEXES"))
				return List.of(index("A", "T", "PK_T", "C", "Y", "A"), index("A", "U", "IX_U", "C", null, "A"));
			if (sql.contains("MASTER.SQL_CHECKS") && includeChecks.get())
				return List.of(row("TABLE_SCHEMA", "A", "TABLE_NAME", "U", "CONSTRAINT_NAME", "CK_U", "CHK_SOURCE_LEN",
						5, "CHK_SOURCE", new byte[] { 67, 32, 62, 32, 48 }, "CHECK_PEND2", null));
			return List.of();
		});
		var metadata = FakeJdbc.proxy(java.sql.DatabaseMetaData.class, (proxy, method, args) -> {
			if (method.getName().equals("getColumns")) {
				calls.incrementAndGet();
				assertNull(args[2]);
				return FakeJdbc.rows(List.of(column("A", "T", "C", "INTEGER", java.sql.Types.INTEGER, 10),
						column("A", "U", "C", "INTEGER", java.sql.Types.INTEGER, 10)));
			}
			return method.invoke(FakeJdbc.metadata("HiRDB", "10.08"), args);
		});
		var connection = FakeJdbc.proxy(Connection.class,
				(proxy, method, args) -> method.getName().equals("getMetaData") ? metadata : method.invoke(base, args));
		HiRDB configured = ((HiRDB) DialectHolder.defaultDialect)
				.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		var tables = configured.getCatalogReader().getSchemaReader().getTableReader().getAllFull(connection);
		assertEquals(2, tables.size());
		assertEquals(7, calls.get());
		assertEquals(1, tables.get(0).getColumns().size());
		assertEquals(1, tables.get(1).getColumns().size());
		assertEquals(1, tables.get(0).getConstraints().getUniqueConstraints().size());
		assertTrue(tables.get(0).getIndexes().isEmpty());
		assertEquals(1, tables.get(1).getIndexes().size());
		assertEquals("C > 0", tables.get(1).getConstraints().getCheckConstraints().getFirst().getExpression());
		assertTrue(configured.createSqlFactoryRegistry().createSql(tables.get(1), SqlType.CREATE).getFirst()
				.getSqlText().contains("CONSTRAINT CK_U CHECK (C > 0)"));
		includeChecks.set(false);
		assertThrows(RuntimeException.class,
				() -> configured.getCatalogReader().getSchemaReader().getTableReader().getAllFull(connection),
				"Missing CHECK dictionary rows must not produce an incomplete table snapshot");
	}

	@Test
	void japaneseExactNamesUseOneBroaderJdbcCallAndExactFiltering() {
		var base = FakeJdbc.connection(calls, queries, sql -> List.of());
		var metadata = FakeJdbc.proxy(java.sql.DatabaseMetaData.class, (proxy, method, args) -> {
			if (method.getName().equals("getColumns")) {
				calls.incrementAndGet();
				assertNull(args[2]);
				return FakeJdbc.rows(List.of(column("A", "検証表", "列", "INTEGER", java.sql.Types.INTEGER, 10),
						column("A", "別の表", "列", "INTEGER", java.sql.Types.INTEGER, 10)));
			}
			return method.invoke(FakeJdbc.metadata("HiRDB", "10.00"), args);
		});
		var connection = FakeJdbc.proxy(Connection.class,
				(proxy, method, args) -> method.getName().equals("getMetaData") ? metadata : method.invoke(base, args));
		var reader = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader()
				.getColumnReader();
		var context = new com.sqlapp.data.parameter.ParametersContext();
		context.put("schemaName", "A");
		context.put("tableName", "検証表");
		var columns = reader.getAll(connection, context);
		assertEquals(1, columns.size());
		assertEquals("検証表", columns.getFirst().getTableName());
		assertEquals(2, calls.get());
	}

}
