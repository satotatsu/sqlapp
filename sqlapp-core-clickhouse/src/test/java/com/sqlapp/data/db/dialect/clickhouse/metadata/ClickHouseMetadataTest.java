/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.JdbcQueryHandler;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;

/** Catalog fixtures; no external database is used. */
class ClickHouseMetadataTest {
	@Test
	void readsSkippingIndexesAndUnpopulatedProjectionsInBatches() {
		Fixture fixture = new Fixture();
		fixture.rows.add(Map.of("index_name", "ix", "table_schema", "db", "table_name", "t", "type_full",
				"bloom_filter(0.01)", "expr", "payload", "granularity", "3"));
		var indexReader = new ClickHouseIndexReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var indexes = indexReader.doGetAll(null, new ParametersContext(), null);
		assertEquals(1, fixture.queries.size());
		assertFalse(indexes.getFirst().isUnique());
		assertEquals("bloom_filter(0.01)", indexes.getFirst().getSpecifics().get("clickhouse.type"));
		fixture.rows.clear();
		fixture.queries.clear();
		for (String table : List.of("t1", "t2")) {
			var row = tableRow(table);
			row.put("create_table_query", "CREATE TABLE db." + table
					+ " (id UInt64, PROJECTION p (SELECT id ORDER BY id)) ENGINE = MergeTree ORDER BY id");
			fixture.rows.add(row);
		}
		var projectionReader = new ClickHouseProjectionReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var projections = projectionReader.doGetAll(null, new ParametersContext(), null);
		assertEquals(List.of("t1/p", "t2/p"), projections.stream().map(Projection::getName).toList());
		assertEquals(1, fixture.queries.size());
		assertEquals("p", projections.getFirst().getSpecifics().get("clickhouse.name"));
	}

	@Test
	void tablesAreReadInOneQueryAndKeepExecutableDefinition() throws Exception {
		Fixture fixture = new Fixture();
		for (int i = 0; i < 100; i++)
			fixture.rows.add(tableRow("t" + i));
		var reader = new ClickHouseTableReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var tables = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(100, tables.size());
		assertEquals(1, fixture.queries.size());
		assertTrue(fixture.queries.getFirst().contains("system.tables"));
		assertFalse(fixture.queries.getFirst().contains("SHOW CREATE"));
		var table = tables.getFirst();
		assertTrue(table.getConstraints().isEmpty(), "MergeTree primary key must not be reported as unique");
		assertEquals("id", table.getSpecifics().get("clickhouse.primary_key"));
		Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		assertEquals("CREATE TABLE db.t0 (id UInt64) ENGINE = MergeTree ORDER BY id", DialectHolder.defaultDialect
				.createSqlFactoryRegistry().createSql(restored, SqlType.CREATE).getFirst().getSqlText());
	}

	@Test
	void columnsKeepOrderTypesAndGenerationKindsWithOneQuery() {
		Fixture fixture = new Fixture();
		fixture.rows.add(columnRow("id", "UInt64", "", ""));
		fixture.rows.add(columnRow("text", "LowCardinality(Nullable(String))", "DEFAULT", "'a'"));
		fixture.rows.add(columnRow("derived", "UInt64", "MATERIALIZED", "id * 2"));
		fixture.rows.add(columnRow("alias", "UInt64", "ALIAS", "id + 1"));
		fixture.rows.add(columnRow("tuple", "Tuple(MixedCase UInt64, `with  spaces` String)", "", ""));
		var reader = new ClickHouseColumnReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		var columns = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(1, fixture.queries.size());
		assertEquals(List.of("id", "text", "derived", "alias", "tuple"),
				columns.stream().map(Column::getName).toList());
		assertTrue(fixture.queries.getFirst().contains("default_kind != 'EPHEMERAL'"));
		assertTrue(columns.get(0).isNotNull());
		assertFalse(columns.get(1).isNotNull());
		assertEquals("'a'", columns.get(1).getDefaultValue());
		assertEquals("id * 2", columns.get(2).getFormula());
		assertNull(columns.get(2).getDefaultValue());
		assertEquals("ALIAS", columns.get(3).getSpecifics().get("clickhouse.default_kind"));
		columns.get(4).setDataTypeName(columns.get(4).getDataTypeName());
		assertEquals("Tuple(MixedCase UInt64, `with  spaces` String)", columns.get(4).getDataTypeName());
	}

	@Test
	void missingDdlAndUnknownDefaultKindsFail() {
		Fixture fixture = new Fixture();
		var row = tableRow("broken");
		row.put("create_table_query", "");
		fixture.rows.add(row);
		var reader = new ClickHouseTableReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		assertThrows(RuntimeException.class, () -> reader.doGetAll(null, new ParametersContext(), null));
		fixture.rows.clear();
		fixture.rows.add(columnRow("c", "Int8", "UNRECOGNIZED", "x"));
		var columns = new ClickHouseColumnReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		assertThrows(RuntimeException.class, () -> columns.doGetAll(null, new ParametersContext(), null));
	}

	@Test
	void filtersAreBoundAndKeepCase() {
		Fixture fixture = new Fixture();
		var reader = new ClickHouseTableReader(DialectHolder.defaultDialect) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				return fixture.execute(n, p, h);
			}
		};
		ParametersContext context = new ParametersContext();
		context.put("schemaName", List.of("MixedDb"));
		context.put("tableName", List.of("a'quoted"));
		reader.doGetAll(null, context, null);
		String sql = fixture.queries.getFirst();
		assertTrue(sql.contains("database IN"), sql);
		assertTrue(sql.contains("name IN"), sql);
		assertFalse(sql.contains("a'quoted"), sql);
	}

	@Test
	void readerTreeUsesSchemaModelAndDisablesRelationalMetadata() {
		var catalog = DialectHolder.defaultDialect.getCatalogReader();
		var schema = catalog.getSchemaReader();
		assertInstanceOf(ClickHouseSchemaReader.class, schema);
		assertInstanceOf(ClickHouseMviewReader.class, schema.getMviewReader());
		assertNull(schema.getSequenceReader());
		assertNull(schema.getTableReader().getUniqueConstraintReader());
		assertNull(schema.getTableReader().getForeignKeyConstraintReader());
	}

	private static Map<String, Object> tableRow(String name) {
		return new HashMap<>(Map.of("table_name", name, "table_schema", "db", "remarks", "table comment",
				"create_table_query", "CREATE TABLE db." + name + " (id UInt64) ENGINE = MergeTree ORDER BY id;",
				"engine", "MergeTree", "engine_full", "MergeTree ORDER BY id", "partition_key", "", "sorting_key", "id",
				"primary_key", "id", "sampling_key", ""));
	}

	private static Map<String, Object> columnRow(String name, String type, String kind, String expression) {
		return Map.of("column_name", name, "table_schema", "db", "table_name", "t", "data_type", type, "default_kind",
				kind, "default_expression", expression, "remarks", "column comment", "compression_codec", "");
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
