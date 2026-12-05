/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.databricks.DialectHolder;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.JdbcQueryHandler;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;

class DatabricksMetadataTest {
	@Test
	void readsColumnsInOneQueryAndPreservesComplexTypesAndIdentity() {
		Fixture fixture = new Fixture();
		fixture.rows.add(column("Id", "BIGINT", "NO"));
		fixture.rows.add(column("Payload", "STRUCT<MiXeD: ARRAY<DECIMAL(38,12)>>", "YES"));
		var reader = new DatabricksColumnReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var result = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(1, fixture.queries.size());
		assertEquals(List.of("Id", "Payload"), result.stream().map(Column::getName).toList());
		assertEquals("main", result.getFirst().getCatalogName());
		assertEquals("app", result.getFirst().getSchemaName());
		assertTrue(result.getFirst().isNotNull());
		assertFalse(result.getLast().isNotNull());
		assertEquals(DataType.OTHER, result.getLast().getDataType());
		assertEquals("MiXeD", result.getLast().getTypeStructure().fields().getFirst().name());
		assertEquals(com.sqlapp.data.schemas.TypeStructure.Kind.LIST,
				result.getLast().getTypeStructure().fields().getFirst().type().kind());
		assertEquals("STRUCT<MiXeD: ARRAY<DECIMAL(38,12)>>", result.getLast().getDataTypeName());
		assertTrue(fixture.queries.getFirst()
				.contains("ORDER BY table_catalog, table_schema, table_name, ordinal_position"));
	}

	@Test
	void listsTablesOnceAndFetchesExactlyOneDdlPerTableAfterListing() {
		Fixture fixture = new Fixture();
		for (String name : List.of("a`b", "t2"))
			fixture.rows.add(table(name));
		List<String> ddlQueries = new ArrayList<>();
		int[] closed = { 0 };
		Connection connection = ddlConnection(ddlQueries, closed,
				"CREATE TABLE main.app.t (id BIGINT GENERATED ALWAYS AS IDENTITY) USING DELTA;", false);
		var reader = new DatabricksTableReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				assertTrue(ddlQueries.isEmpty());
				return fixture.execute(n, p, h);
			}
		};
		var result = reader.doGetAll(connection, new ParametersContext(), null);
		assertEquals(1, fixture.queries.size());
		assertEquals(2, ddlQueries.size());
		assertEquals("MANAGED", result.getFirst().getStorageManagement());
		assertEquals("DELTA", result.getFirst().getTableFormat());
		assertEquals("SHOW CREATE TABLE `main`.`app`.`a``b`", ddlQueries.getFirst());
		assertEquals(4, closed[0], "Both statements and result sets must close");
		assertTrue(DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(result.getFirst(), SqlType.CREATE)
				.getFirst().getSqlText().contains("GENERATED ALWAYS AS IDENTITY"));
	}

	@Test
	void ddlFailuresNeverProducePartialDefinitionsAndAlwaysCloseResources() {
		for (String ddl : Arrays.asList(null, " ")) {
			int[] closed = { 0 };
			var c = ddlConnection(new ArrayList<>(), closed, ddl, false);
			assertThrows(IllegalStateException.class,
					() -> DatabricksDdl.read(c, DialectHolder.defaultDialect, new Table("t")));
			assertEquals(2, closed[0]);
		}
		int[] closed = { 0 };
		assertThrows(IllegalStateException.class,
				() -> DatabricksDdl.read(ddlConnection(new ArrayList<>(), closed, "CREATE TABLE t(id INT)", true),
						DialectHolder.defaultDialect, new Table("t")));
		assertEquals(2, closed[0]);
	}

	@Test
	void boundFiltersIncludeEveryIdentityComponent() {
		Fixture fixture = new Fixture();
		var reader = new DatabricksColumnReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		ParametersContext p = new ParametersContext();
		p.put("catalogName", List.of("main"));
		p.put("schemaName", List.of("app"));
		p.put("tableName", List.of("a'quoted"));
		p.put("columnName", List.of("MiXeD"));
		reader.doGetAll(null, p, null);
		String sql = fixture.queries.getFirst();
		for (String name : List.of("table_catalog", "table_schema", "table_name"))
			assertTrue(sql.contains(name + " IN"), sql);
		assertTrue(sql.contains("lower(column_name) IN"), sql);
		assertEquals(List.of("mixed"), p.get("columnName"));
		assertFalse(sql.contains("a'quoted"));
		assertFalse(sql.contains("MiXeD"));
	}

	@Test
	void viewUsesCompleteDdlInsteadOfUnavailableInformationSchemaText() {
		Fixture fixture = new Fixture();
		fixture.rows.add(table("v"));
		var reader = new DatabricksViewReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		String ddl = "CREATE VIEW main.app.v (different_name) AS SELECT id FROM main.app.t";
		var views = reader.doGetAll(ddlConnection(new ArrayList<>(), new int[] { 0 }, ddl, false),
				new ParametersContext(), null);
		assertEquals(ddl, String.join(System.lineSeparator(), views.getFirst().getDefinition()));
		assertEquals(ddl, DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(views.getFirst(), SqlType.CREATE).getFirst().getSqlText());
	}

	@Test
	void treeDisablesUnsupportedReaders() {
		var schemas = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader();
		assertInstanceOf(DatabricksSchemaReader.class, schemas);
		assertInstanceOf(DatabricksColumnReader.class, schemas.getTableReader().getColumnReader());
		assertNull(schemas.getSequenceReader());
		assertNull(schemas.getFunctionReader());
		assertNull(((DatabricksTableReader) schemas.getTableReader()).newIndexReader());
	}

	@Test
	void catalogsAndSchemasKeepTheirOwnersAndCommentsInOneQuery() {
		Fixture catalogs = new Fixture();
		catalogs.rows.add(Map.of("catalog_name", "main", "remarks", "catalog"));
		var cr = new DatabricksCatalogReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return catalogs.execute(n, p, h);
			}
		};
		assertEquals("catalog", cr.doGetAll(null, new ParametersContext(), null).getFirst().getRemarks());
		assertEquals(1, catalogs.queries.size());
		Fixture schemas = new Fixture();
		schemas.rows.add(Map.of("catalog_name", "main", "schema_name", "app", "remarks", "schema"));
		var sr = new DatabricksSchemaReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return schemas.execute(n, p, h);
			}
		};
		var result = sr.doGetAll(null, new ParametersContext(), null);
		assertEquals("main", result.getFirst().getCatalogName());
		assertEquals("schema", result.getFirst().getRemarks());
		assertEquals(1, schemas.queries.size());
	}

	@Test
	void specializedRelationsFailBeforeOrdinaryTableDdlIsRequested() {
		for (String type : List.of("MATERIALIZED_VIEW", "STREAMING_TABLE")) {
			Fixture fixture = new Fixture();
			var row = new HashMap<>(table("special"));
			row.put("table_type", type);
			fixture.rows.add(row);
			var reader = new DatabricksTableReader(DialectHolder.defaultDialect) {
				@Override
				protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p,
						ResultSetNextHandler h) {
					return fixture.execute(n, p, h);
				}
			};
			assertThrows(RuntimeException.class, () -> reader.doGetAll(null, new ParametersContext(), null));
			assertEquals(1, fixture.queries.size());
		}
	}

	private static Map<String, Object> table(String name) {
		return Map.of("table_catalog", "main", "table_schema", "app", "table_name", name, "table_type", "MANAGED",
				"data_source_format", "DELTA");
	}

	private static Map<String, Object> column(String name, String type, String nullable) {
		return Map.of("table_catalog", "main", "table_schema", "app", "table_name", "t", "column_name", name,
				"full_data_type", type, "is_nullable", nullable);
	}

	private static Connection ddlConnection(List<String> queries, int[] closed, String ddl, boolean multiple) {
		return (Connection) Proxy.newProxyInstance(DatabricksMetadataTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (p, m, a) -> {
					if (!m.getName().equals("createStatement"))
						throw new AssertionError(m.getName());
					return Proxy.newProxyInstance(DatabricksMetadataTest.class.getClassLoader(),
							new Class<?>[] { Statement.class }, (sp, sm, sa) -> {
								if (sm.getName().equals("close")) {
									closed[0]++;
									return null;
								}
								if (!sm.getName().equals("executeQuery"))
									throw new AssertionError(sm.getName());
								queries.add((String) sa[0]);
								int[] index = { 0 };
								return Proxy.newProxyInstance(DatabricksMetadataTest.class.getClassLoader(),
										new Class<?>[] { ResultSet.class }, (rp, rm, ra) -> switch (rm.getName()) {
										case "next" -> ++index[0] <= (multiple ? 2 : 1);
										case "getString" -> ddl;
										case "close" -> {
											closed[0]++;
											yield null;
										}
										default -> throw new AssertionError(rm.getName());
										});
							});
				});
	}

	@Test
	void keyMetadataUsesOneQueryAndKeepsCatalogIdentity() {
		Fixture fixture = new Fixture();
		for (String catalog : List.of("a", "b"))
			for (String col : List.of("first", "second"))
				fixture.rows.add(Map.of("table_catalog", catalog, "table_schema", "app", "table_name", "t",
						"constraint_name", "pk", "column_name", col, "constraint_type", "PRIMARY KEY"));
		var reader = new DatabricksUniqueConstraintReader(DialectHolder.databricks14_1) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var keys = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(2, keys.size());
		assertEquals(1, fixture.queries.size());
		assertEquals("a", keys.get(0).getCatalogName());
		assertEquals("b", keys.get(1).getCatalogName());
		assertEquals(List.of("first", "second"), keys.getFirst().getColumns().stream().map(x -> x.getName()).toList());
		assertEquals(Boolean.FALSE, keys.getFirst().getEnforced());
	}

	@Test
	void foreignKeysPairReferencedColumnsAndRejectInvisibleParents() {
		Fixture fixture = new Fixture();
		fixture.rows.add(Map.of("table_catalog", "child_catalog", "table_schema", "app", "table_name", "child",
				"constraint_name", "fk", "column_name", "child_id", "ref_catalog_name", "child_catalog",
				"ref_schema_name", "other", "ref_table_name", "parent", "ref_column_name", "parent_id"));
		var reader = new DatabricksForeignKeyConstraintReader(DialectHolder.databricks14_1) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var keys = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(1, fixture.queries.size());
		assertEquals("child_catalog", keys.getFirst().getRelatedColumns().getFirst().getColumn().getCatalogName());
		assertEquals("parent_id", keys.getFirst().getRelatedColumns().getFirst().getName());
		fixture.rows.clear();
		fixture.rows.add(Map.of("table_catalog", "a", "table_schema", "s", "table_name", "t", "constraint_name", "fk",
				"column_name", "id"));
		assertThrows(RuntimeException.class, () -> reader.doGetAll(null, new ParametersContext(), null));
	}

	@Test
	void crossCatalogForeignKeyUsesOneQueryAndKeepsTargetThroughXmlAndDdl() throws Exception {
		Fixture fixture = new Fixture();
		fixture.rows.add(Map.of("table_catalog", "child_catalog", "table_schema", "app", "table_name", "parent",
				"constraint_name", "cross_fk", "column_name", "child_id", "ref_catalog_name", "parent_catalog",
				"ref_schema_name", "app", "ref_table_name", "parent", "ref_column_name", "parent_id"));
		var dialect = com.sqlapp.data.db.dialect.databricks.Databricks.fromServerVersion("2026.46", true);
		var reader = new DatabricksForeignKeyConstraintReader(dialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var key = reader.doGetAll(null, new ParametersContext(), null).getFirst();
		assertEquals(1, fixture.queries.size());
		Schema schema = new Schema("app").setCatalogName("child_catalog").setDialect(dialect);
		dialect.applyProductInfo(schema);
		Table local = new Table("parent");
		schema.getTables().add(local);
		local.getColumns().add(new Column("child_id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		local.getColumns().add(new Column("parent_id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		local.getConstraints().add(key);
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		var copy = restored.getTables().getFirst().getConstraints().getForeignKeyConstraints().getFirst();
		assertEquals("parent_catalog", copy.getRelatedTable().getCatalogName());
		assertNotSame(restored.getTables().getFirst(), copy.getRelatedTable());
		String sql = restored.getDialect().createSqlFactoryRegistry()
				.createSql(copy, com.sqlapp.data.db.sql.SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("REFERENCES `parent_catalog`.`app`.`parent`"), sql);
		String schemaSql = restored.getDialect().createSqlFactoryRegistry()
				.createSql(restored, com.sqlapp.data.db.sql.SqlType.CREATE).toString();
		assertTrue(schemaSql.contains("REFERENCES `parent_catalog`.`app`.`parent`"), schemaSql);
		Table changed = restored.getTables().getFirst().clone();
		Table otherParent = new Table("parent").setCatalogName("third_catalog").setSchemaName("app");
		otherParent.getColumns().add(new Column("parent_id"));
		changed.getConstraints().getForeignKeyConstraints().getFirst()
				.setRelatedColumns(otherParent.getColumns().getFirst());
		String alter = restored.getDialect().createSqlFactoryRegistry()
				.createSql(restored.getTables().getFirst().diff(changed), com.sqlapp.data.db.sql.SqlType.ALTER)
				.toString();
		assertTrue(alter.contains("DROP CONSTRAINT"), alter);
		assertTrue(alter.contains("REFERENCES `third_catalog`.`app`.`parent`"), alter);
		assertEquals(1, fixture.queries.size());
	}

	@Test
	void tableFunctionMetadataUsesTwoBatchedQueriesAndOneDescribe() {
		Fixture functions = new Fixture(), columns = new Fixture();
		Map<String, Object> function = new HashMap<>();
		function.put("routine_catalog", "main");
		function.put("routine_schema", "app");
		function.put("routine_name", "f");
		function.put("routine_definition", "SELECT x AS result");
		function.put("routine_body", "SQL");
		function.put("data_type", "TABLE_TYPE");
		function.put("is_deterministic", "true");
		function.put("parameter_name", "x");
		function.put("parameter_type", "INT");
		functions.rows.add(function);
		for (String name : List.of("result", "other"))
			columns.rows.add(Map.of("routine_catalog", "main", "routine_schema", "app", "routine_name", "f",
					"column_name", name, "full_data_type", "INT", "remarks", "result comment"));
		var reader = new DatabricksFunctionReader(DialectHolder.databricks14_1) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return (n.eval(p).getSql().contains("routine_columns") ? columns : functions).execute(n, p, h);
			}
		};
		List<String> descriptions = new ArrayList<>();
		int[] closed = { 0 };
		var result = reader.doGetAll(
				ddlConnection(descriptions, closed, "Input: x INT DEFAULT 4\nReturns: result INT", false),
				new ParametersContext(), null);
		assertEquals(1, functions.queries.size());
		assertEquals(1, columns.queries.size());
		assertEquals(1, descriptions.size());
		assertEquals(2, closed[0]);
		Function f = result.getFirst();
		assertEquals(FunctionType.Table, f.getFunctionType());
		assertEquals("4", f.getArguments().getFirst().getDefaultValue());
		assertEquals(2, f.getReturning().getTable().getColumns().size());
		assertTrue(f.getDefinition() == null || f.getDefinition().isEmpty());
	}

	@Test
	void scalarFunctionNestedFieldCaseSurvivesMetadataMapping() {
		Fixture fixture = new Fixture();
		fixture.rows.add(Map.of("routine_catalog", "main", "routine_schema", "app", "routine_name", "f",
				"routine_definition", "named_struct('OutputField', x.InputField)", "routine_body", "SQL", "data_type",
				"STRUCT", "full_data_type", "STRUCT<OutputField:INT>", "parameter_name", "x", "parameter_type",
				"STRUCT<InputField:INT>"));
		var reader = new DatabricksFunctionReader(DialectHolder.databricks14_1) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var functions = reader.doGetAll(
				ddlConnection(new ArrayList<>(), new int[] { 0 },
						"Input: x STRUCT<InputField:INT>\nReturns: STRUCT<OutputField:INT>", false),
				new ParametersContext(), null);
		Function f = functions.getFirst();
		assertEquals("STRUCT<InputField:INT>", f.getArguments().getFirst().getDataTypeName());
		assertEquals("STRUCT<OutputField:INT>", f.getReturning().getDataTypeName());
		String ddl = DialectHolder.databricks14_1.createSqlFactoryRegistry().createSql(f, SqlType.CREATE).getFirst()
				.getSqlText();
		assertTrue(ddl.contains("STRUCT<InputField:INT>"), ddl);
		assertTrue(ddl.contains("STRUCT<OutputField:INT>"), ddl);
		assertEquals(1, fixture.queries.size());
	}

	private static final class Fixture {
		final List<Map<String, Object>> rows = new ArrayList<>();
		final List<String> queries = new ArrayList<>();

		JdbcQueryHandler execute(SqlNode node, ParametersContext parameters, ResultSetNextHandler handler) {
			queries.add(node.eval(parameters).getSql());
			try {
				for (var row : rows) {
					ResultSet nativeResult = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
							new Class<?>[] { ResultSet.class }, (p, m, a) -> {
								if (m.getName().equals("getString") || m.getName().equals("getObject"))
									return row.get(a[0]);
								throw new AssertionError(m.getName());
							});
					ExResultSet rs = new ExResultSet(nativeResult) {
						@Override
						public boolean contains(String label) {
							return row.containsKey(label);
						}
					};
					handler.handleResultSetNext(rs);
				}
			} catch (SQLException e) {
				throw new RuntimeException(e);
			}
			return null;
		}
	}
}
