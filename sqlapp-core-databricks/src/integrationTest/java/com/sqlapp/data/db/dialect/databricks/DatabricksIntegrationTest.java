/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/**
 * Destructive operations are confined to a newly created, UUID-named schema.
 */
class DatabricksIntegrationTest {
	@Test
	void preservesSchemaForEngineRejectedMapKeys() throws Exception {
		withSchema((c, d, s) -> {
			String[] types = { "VARIANT", "GEOMETRY(3857)", "GEOGRAPHY(4326)", "ARRAY<VARIANT>",
					"STRUCT<g:GEOMETRY(3857)>" };
			String date = "CAST(DATE '2026-12-03' AS VARIANT)", geometry = "st_geomfromtext('POINT(1 2)',3857)";
			String[] values = { date, geometry, "st_geogfromtext('POINT(1 2)')", "array(" + date + ")",
					"named_struct('g'," + geometry + ")" };
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				for (int i = 0; i < types.length; i++) {
					String query = "SELECT typeof(map(" + values[i] + ",'value'))";
					SQLException failure = assertThrows(SQLException.class, () -> {
						try (var rs = st.executeQuery(query)) {
							while (rs.next())
								rs.getString(1);
						}
					});
					assertEquals("42K09", failure.getSQLState());
					assertTrue(failure.getMessage().contains("INVALID_MAP_KEY_TYPE"));
					String name = d.getObjectFullName(s.getCatalogName(), s.getName(), "key_probe_" + i);
					st.execute("CREATE TABLE " + name + " (payload MAP<" + types[i] + ",STRING>) USING DELTA");
				}
				var reader = d.getCatalogReader().getSchemaReader().getTableReader();
				reader.setCatalogName(s.getCatalogName());
				reader.setSchemaName(s.getName());
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				var tables = reader.getAllFull(c);
				assertEquals(types.length, tables.size());
				snapshot.getTables().addAll(tables);
				Schema restored = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				for (Table table : restored.getTables()) {
					table.setDefinition((String) null);
					Column column = table.getColumns().getFirst();
					assertTrue(column.getDataTypeName().toUpperCase(Locale.ROOT).startsWith("MAP<"));
					UnsupportedOperationException failure = assertThrows(UnsupportedOperationException.class,
							() -> registry.createSql(table, SqlType.INSERT));
					assertTrue(failure.getMessage().contains("INVALID_MAP_KEY_TYPE"));
					for (var op : registry.createSql(table, SqlType.DROP))
						st.execute(op.getSqlText());
					for (var op : registry.createSql(table, SqlType.CREATE))
						st.execute(op.getSqlText());
				}
				System.out.println("LIVE_MAP_KEY_ENGINE_RESTRICTIONS_AND_SCHEMA=PASS");
			}
		});
	}

	@Test
	void preservesSqlNestedVariantsAcrossBatchMergeAndRecreation() throws Exception {
		withSchema((c, d, s) -> {
			Table source = new Table("nested_variant_source").setCatalogName(s.getCatalogName())
					.setSchemaName(s.getName()).setDialect(d);
			source.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			String[] names = { "items", "payload", "by_interval", "by_time" };
			String[] types = { "ARRAY<VARIANT>",
					"STRUCT<MiXeD:ARRAY<MAP<STRING,VARIANT>>,at:TIME(3),amount:DECIMAL(38,12)>",
					"MAP<INTERVAL MONTH,VARIANT>", "MAP<TIME(3),VARIANT>" };
			for (int i = 0; i < names.length; i++) {
				Column column = new Column(names[i]);
				assertTrue(d.setDbType(types[i], null, null, column));
				source.getColumns().add(column);
			}
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				st.setQueryTimeout(240);
				st.execute("SET TIME ZONE 'UTC'");
				for (var op : registry.createSql(source, SqlType.CREATE))
					st.execute(op.getSqlText());
				String date = "CAST(DATE '2026-12-03' AS VARIANT)", binary = "CAST(unhex('00ff80') AS VARIANT)",
						nil = "CAST(NULL AS VARIANT)";
				String tree = "to_variant_object(named_struct('when',DATE '2026-12-03','bits',unhex('00ff80'),'items',array("
						+ date + ",parse_json('null'))))";
				String array = "array(" + nil + ",parse_json('null')," + date + "," + tree + ")";
				String payload = "named_struct('MiXeD',array(CAST(NULL AS MAP<STRING,VARIANT>),map('sql_null'," + nil
						+ ",'variant_null',parse_json('null'),'date'," + date + ",'tree'," + tree
						+ ")),'at',CAST('12:34:56.123' AS TIME(3)),'amount',CAST(12345678901234567890123456.123456789012 AS DECIMAL(38,12)))";
				String monthMap = "map(INTERVAL '-1' MONTH," + binary + ",INTERVAL '12' MONTH," + nil + ")";
				String timeMap = "map(CAST('12:00' AS TIME(3))," + tree
						+ ",CAST('00:00:00.001' AS TIME(3)),parse_json('null'))";
				String sourceName = d.getObjectFullName(s.getCatalogName(), s.getName(), source.getName());
				st.execute("INSERT INTO " + sourceName + " VALUES (1," + array + "," + payload + "," + monthMap + ","
						+ timeMap + ")");
				Table read = readTable(c, d, s, source.getName());
				read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				Table target = source.clone().setName("nested_variant_target");
				target.setPrimaryKey(target.getColumns().getFirst());
				Row expected = target.newRow();
				expected.put("id", 1);
				int sourceCount = 0;
				for (Row row : read.getRows()) {
					for (String name : names)
						expected.put(name, row.get(name));
					sourceCount++;
				}
				assertEquals(1, sourceCount);
				assertTrue(((String) expected.get("items")).startsWith("[null,{\"type\":\"VOID\",\"value\":null}"));
				target.getRows().add(expected);
				for (var op : registry.createSql(target, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, target,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				String exported = expected.get("items");
				expected.put("items",
						exported.substring(0, exported.length() - 1) + ",{\"type\":\"TIMESTAMP\",\"value\":\"-1\"}]");
				for (var node : registry.createSqlNodes(target, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, expected);
				Row nulls = target.newRow();
				nulls.put("id", 2);
				for (var op : registry.createSql(nulls, State.Added))
					st.execute(op.getSqlText());
				Table multi = target.clone();
				multi.getRows().clear();
				for (int id : new int[] { 3, 4 }) {
					Row row = multi.newRow();
					row.put("id", id);
					for (String name : names)
						row.put(name, expected.get(name));
					multi.getRows().add(row);
				}
				for (var node : registry.createSqlNodes(multi, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(c, multi);
				for (String zone : new String[] { "UTC", "Asia/Tokyo" }) {
					st.execute("SET TIME ZONE '" + zone + "'");
					assertNestedJsonRows(c, d, s, target, expected, 4);
				}
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(readTable(c, d, s, target.getName()));
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				restored.setDefinition((String) null);
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(expected, State.Added))
					st.execute(op.getSqlText());
				assertNestedJsonRows(c, d, s, restored, expected, 1);
				String targetName = d.getObjectFullName(s.getCatalogName(), s.getName(), target.getName());
				try (var rs = st.executeQuery(
						"SELECT items[0] IS NULL,is_variant_null(items[1]),schema_of_variant(items[2]),schema_of_variant(payload.MiXeD[1]['date']),payload.MiXeD[1]['sql_null'] IS NULL,is_variant_null(payload.MiXeD[1]['variant_null']) FROM "
								+ targetName)) {
					assertTrue(rs.next());
					assertTrue(rs.getBoolean(1));
					assertTrue(rs.getBoolean(2));
					assertEquals("DATE", rs.getString(3));
					assertEquals("DATE", rs.getString(4));
					assertTrue(rs.getBoolean(5));
					assertTrue(rs.getBoolean(6));
				}
				System.out.println("LIVE_SQL_NESTED_VARIANT=PASS");
			}
		});
	}

	@Test
	void transfersVariantsWithConfiguredBudgets() throws Exception {
		withSchema((c, d, s) -> {
			var limits = new com.sqlapp.data.db.dialect.databricks.util.DatabricksVariantLimits(40, 2048);
			var handler = new com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler();
			String leaf = "{\"type\":\"VOID\",\"value\":null}";
			String deep = leaf;
			for (int i = 0; i < 33; i++)
				deep = "{\"type\":\"ARRAY\",\"value\":[" + deep + "]}";
			String wide = "{\"type\":\"ARRAY\",\"value\":[" + String.join(",", Collections.nCopies(1024, leaf)) + "]}";
			for (String type : new String[] { "VARIANT", "ARRAY<VARIANT>" }) {
				Column column = new Column("payload");
				assertTrue(d.setDbType(type, null, null, column));
				limits.applyTo(column);
				for (String tree : new String[] { deep, wide }) {
					String input = type.equals("VARIANT") ? tree : "[" + tree + "]";
					String sql = "SELECT " + handler.readExpression(handler.writeExpression("?", column), column);
					try (var statement = c.prepareStatement(sql)) {
						statement.setQueryTimeout(180);
						handler.setObject(statement, 1, input, column);
						try (var rs = statement.executeQuery()) {
							assertTrue(rs.next());
							assertEquals(input, handler.getObject(rs, 1, column));
							assertFalse(rs.next());
						}
					}
				}
			}
			Column tight = new Column("payload");
			assertTrue(d.setDbType("VARIANT", null, null, tight));
			new com.sqlapp.data.db.dialect.databricks.util.DatabricksVariantLimits(1, 2).applyTo(tight);
			try (var st = c.createStatement()) {
				String sql = handler.readExpression("parse_json('[0,1]')", tight);
				SQLException failure = assertThrows(SQLException.class, () -> {
					try (var rs = st.executeQuery("SELECT " + sql)) {
						while (rs.next())
							rs.getString(1);
					}
				});
				assertTrue(failure.getMessage().contains("exceeds 2 nodes"));
			}
			System.out.println("LIVE_CONFIGURED_VARIANT_BUDGETS=PASS");
		});
	}

	@Test
	void preservesTypedVariantTreesAcrossBatchMergeAndRecreation() throws Exception {
		withSchema((c, d, s) -> {
			Table source = new Table("variant_tree_source").setCatalogName(s.getCatalogName())
					.setSchemaName(s.getName()).setDialect(d);
			source.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			Column payload = new Column("payload");
			assertTrue(d.setDbType("VARIANT", null, null, payload));
			source.getColumns().add(payload);
			var registry = d.createSqlFactoryRegistry();
			String weird = "a.b['quote']\\slash\0\u6771\u4eac";
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				st.execute("SET TIME ZONE 'UTC'");
				for (var op : registry.createSql(source, SqlType.CREATE))
					st.execute(op.getSqlText());
				String date = "CAST(DATE '2026-12-03' AS VARIANT)", binary = "CAST(unhex('00ff80') AS VARIANT)";
				String array = "CAST(array(" + date + "," + binary
						+ ",parse_json('null'),parse_json('[]'),to_variant_object(named_struct('local',TIMESTAMP_NTZ '2026-12-03 12:34:56.123456'))) AS VARIANT)";
				String object = "to_variant_object(named_struct('Mixed'," + array
						+ ",'empty_object',parse_json('{}'),'amount',CAST(12345678901234567890123456.123456789012 AS DECIMAL(38,12))))";
				String special = "to_variant_object(map(" + d.toStringLiteral(weird)
						+ ",CAST(TIMESTAMP_NTZ '2026-12-03 12:34:56.123456' AS VARIANT)))";
				String[] values = { object, array, "parse_json('{}')", "parse_json('[]')", "parse_json('null')", "NULL",
						special };
				var fixtures = new java.util.ArrayList<String>();
				for (int i = 0; i < values.length; i++)
					fixtures.add("(" + (i + 1) + "," + values[i] + ")");
				String sourceName = d.getObjectFullName(s.getCatalogName(), s.getName(), source.getName());
				st.execute("INSERT INTO " + sourceName + " VALUES " + String.join(",", fixtures));
				Table read = readTable(c, d, s, source.getName());
				read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				Map<Integer, String> expected = new LinkedHashMap<>();
				for (Row row : read.getRows())
					expected.put(((Number) row.get("id")).intValue(), row.get("payload"));
				assertEquals(values.length, expected.size());
				assertTrue(expected.get(1).contains("DATE"));
				assertTrue(expected.get(2).contains("BINARY"));
				Table target = source.clone().setName("variant_tree_target");
				target.setPrimaryKey(target.getColumns().getFirst());
				for (var op : registry.createSql(target, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var entry : expected.entrySet()) {
					Row row = target.newRow();
					row.put("id", entry.getKey());
					row.put("payload", entry.getValue());
					target.getRows().add(row);
				}
				assertEquals(expected.size(), com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, target,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				Row merged = target.newRow();
				merged.put("id", 1001);
				merged.put("payload", expected.get(1));
				expected.put(1001, merged.get("payload"));
				for (var node : registry.createSqlNodes(target, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, merged);
				Table multi = target.clone();
				multi.getRows().clear();
				for (int id : new int[] { 100, 101 }) {
					Row row = multi.newRow();
					row.put("id", id);
					row.put("payload", expected.get(id == 100 ? 2 : 3));
					multi.getRows().add(row);
					expected.put(id, row.get("payload"));
				}
				for (var node : registry.createSqlNodes(multi, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(c, multi);
				for (String zone : new String[] { "UTC", "Asia/Tokyo" }) {
					st.execute("SET TIME ZONE '" + zone + "'");
					assertScalarVariantRows(c, d, s, target, expected);
				}
				String targetName = d.getObjectFullName(s.getCatalogName(), s.getName(), target.getName());
				try (var rs = st.executeQuery(
						"SELECT schema_of_variant(CAST(payload AS ARRAY<VARIANT>)[0]),schema_of_variant(CAST(payload AS ARRAY<VARIANT>)[1]),is_variant_null(CAST(payload AS ARRAY<VARIANT>)[2]) FROM "
								+ targetName + " WHERE id=2")) {
					assertTrue(rs.next());
					assertEquals("DATE", rs.getString(1));
					assertEquals("BINARY", rs.getString(2));
					assertTrue(rs.getBoolean(3));
				}
				try (var rs = st.executeQuery("SELECT schema_of_variant(CAST(payload AS MAP<STRING,VARIANT>)["
						+ d.toStringLiteral(weird) + "]) FROM " + targetName + " WHERE id=7")) {
					assertTrue(rs.next());
					assertEquals("TIMESTAMP_NTZ", rs.getString(1));
				}
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(readTable(c, d, s, target.getName()));
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				restored.setDefinition((String) null);
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var entry : expected.entrySet()) {
					Row row = restored.newRow();
					row.put("id", entry.getKey());
					row.put("payload", entry.getValue());
					restored.getRows().add(row);
				}
				assertEquals(expected.size(), com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, restored,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				Row literal = restored.newRow();
				literal.put("id", 999);
				literal.put("payload", expected.get(1));
				for (var op : registry.createSql(literal, State.Added))
					st.execute(op.getSqlText());
				expected.put(999, literal.get("payload"));
				assertScalarVariantRows(c, d, s, restored, expected);
				String projection = d.getDbDataType(payload).getJdbcTypeHandler().readExpression(
						"parse_json(" + d.toStringLiteral("[".repeat(33) + "0" + "]".repeat(33)) + ")", payload);
				SQLException depthFailure = assertThrows(SQLException.class, () -> {
					try (var rs = st.executeQuery("SELECT " + projection)) {
						while (rs.next())
							rs.getString(1);
					}
				});
				assertTrue(depthFailure.getMessage().contains("exceeds 32 levels"));
				String wide = "[" + String.join(",", Collections.nCopies(1024, "0")) + "]";
				String wideProjection = d.getDbDataType(payload).getJdbcTypeHandler()
						.readExpression("parse_json(" + d.toStringLiteral(wide) + ")", payload);
				SQLException sizeFailure = assertThrows(SQLException.class, () -> {
					try (var rs = st.executeQuery("SELECT " + wideProjection)) {
						while (rs.next())
							rs.getString(1);
					}
				});
				assertTrue(sizeFailure.getMessage().contains("exceeds 1024 nodes"));
				System.out.println("LIVE_TYPED_VARIANT_TREE=PASS");
			}
		});
	}

	@Test
	void probesVariantContainerCastsAndAssembly() throws Exception {
		withSchema((c, d, s) -> {
			try (var st = c.createStatement()) {
				String date = "CAST(DATE '2026-12-03' AS VARIANT)";
				String binary = "CAST(unhex('00ff80') AS VARIANT)";
				String array = "CAST(array(" + date + "," + binary + ",parse_json('null')) AS VARIANT)";
				String object = "to_variant_object(map('d'," + date + ",'a'," + array + "))";
				try (var rs = st.executeQuery("SELECT schema_of_variant(CAST(" + array + " AS ARRAY<VARIANT>)[0]),"
						+ "schema_of_variant(CAST(" + array + " AS ARRAY<VARIANT>)[1])," + "schema_of_variant(CAST("
						+ object + " AS MAP<STRING,VARIANT>)['d'])," + "schema_of_variant(to_variant_object(CAST("
						+ object + " AS MAP<STRING,VARIANT>))),"
						+ "from_json('{\"type\":\"OBJECT\",\"value\":{\"d\":{\"type\":\"DATE\",\"value\":\"2026-12-03\"}}}','STRUCT<type:STRING,value:STRING>').value")) {
					assertTrue(rs.next());
					assertEquals("DATE", rs.getString(1));
					assertEquals("BINARY", rs.getString(2));
					assertEquals("DATE", rs.getString(3));
					assertTrue(rs.getString(4).contains("d: DATE"));
					assertTrue(rs.getString(5).contains("2026-12-03"));
				}
				System.out.println("LIVE_VARIANT_CONTAINER_PRIMITIVES=PASS");
			}
		});
	}

	@Test
	void preservesTypedScalarVariantsAcrossBatchMergeAndRecreation() throws Exception {
		withSchema((c, d, s) -> {
			Table source = new Table("variant_source").setCatalogName(s.getCatalogName()).setSchemaName(s.getName())
					.setDialect(d);
			source.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			Column payload = new Column("payload");
			assertTrue(d.setDbType("VARIANT", null, null, payload));
			source.getColumns().add(payload);
			var registry = d.createSqlFactoryRegistry();
			String sourceName = d.getObjectFullName(s.getCatalogName(), s.getName(), source.getName());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				st.execute("SET TIME ZONE 'UTC'");
				for (var op : registry.createSql(source, SqlType.CREATE))
					st.execute(op.getSqlText());
				String[] fixtures = { "NULL", "parse_json('null')", "CAST(DATE '2026-12-03' AS VARIANT)",
						"CAST(TIMESTAMP '1969-12-31 23:59:59.999999' AS VARIANT)",
						"CAST(TIMESTAMP_NTZ '2026-12-03 12:34:56.123456' AS VARIANT)",
						"CAST(unhex('00ff80275c00') AS VARIANT)",
						"CAST(CAST(12345678901234567890123456.123456789012 AS DECIMAL(38,12)) AS VARIANT)",
						"CAST('null' AS VARIANT)", "CAST(true AS VARIANT)",
						"CAST(CAST('-9223372036854775808' AS BIGINT) AS VARIANT)",
						"CAST(CAST('9223372036854775807' AS BIGINT) AS VARIANT)",
						"CAST(CAST('-0.0' AS DOUBLE) AS VARIANT)", "CAST(CAST('NaN' AS DOUBLE) AS VARIANT)",
						"CAST(CAST('Infinity' AS DOUBLE) AS VARIANT)", "CAST(CAST('-Infinity' AS DOUBLE) AS VARIANT)",
						"CAST(CAST('1.2345' AS FLOAT) AS VARIANT)",
						"CAST(CAST(0.00000000000000000000000000000000000001 AS DECIMAL(38,38)) AS VARIANT)",
						"CAST(" + d.toStringLiteral("O'Brien\\path\n\u6771\u4eac\0") + " AS VARIANT)" };
				var inserts = new java.util.ArrayList<String>();
				for (int i = 0; i < fixtures.length; i++)
					inserts.add("(" + (i + 1) + "," + fixtures[i] + ")");
				st.execute("INSERT INTO " + sourceName + " VALUES " + String.join(",", inserts));
				Table read = readTable(c, d, s, source.getName());
				read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				Map<Integer, String> expected = new LinkedHashMap<>();
				for (Row row : read.getRows())
					expected.put(((Number) row.get("id")).intValue(), row.get("payload"));
				assertEquals(fixtures.length, expected.size());
				assertNull(expected.get(1));
				assertTrue(expected.get(2).contains("VOID"));
				assertTrue(expected.get(3).contains("DATE"));
				assertTrue(expected.get(4).contains("\"-1\""));
				assertTrue(expected.get(6).contains("00ff80275c00"));
				Table target = source.clone().setName("variant_target");
				target.setPrimaryKey(target.getColumns().getFirst());
				for (var op : registry.createSql(target, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var entry : expected.entrySet()) {
					Row row = target.newRow();
					row.put("id", entry.getKey());
					row.put("payload", entry.getValue());
					target.getRows().add(row);
				}
				assertEquals(expected.size(), com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, target,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				Row changed = target.getRows().stream().filter(r -> ((Number) r.get("id")).intValue() == 8).findFirst()
						.orElseThrow();
				changed.put("payload", "{\"type\":\"STRING\",\"value\":\"updated\"}");
				expected.put(8, changed.get("payload"));
				for (var node : registry.createSqlNodes(target, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, changed);
				Table multi = target.clone();
				multi.getRows().clear();
				for (int id : new int[] { 100, 101 }) {
					Row item = multi.newRow();
					item.put("id", id);
					item.put("payload", expected.get(id == 100 ? 3 : 2));
					multi.getRows().add(item);
					expected.put(id, item.get("payload"));
				}
				for (var node : registry.createSqlNodes(multi, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(c, multi);
				for (String zone : new String[] { "UTC", "Asia/Tokyo" }) {
					st.execute("SET TIME ZONE '" + zone + "'");
					assertScalarVariantRows(c, d, s, target, expected);
				}
				String targetName = d.getObjectFullName(s.getCatalogName(), s.getName(), target.getName());
				try (var rs = st.executeQuery("SELECT count(*) FROM " + sourceName + " s JOIN " + targetName
						+ " t ON s.id=t.id WHERE s.id<>8 AND NOT (schema_of_variant(s.payload) <=> schema_of_variant(t.payload) AND to_json(s.payload) <=> to_json(t.payload))")) {
					assertTrue(rs.next());
					assertEquals(0, rs.getInt(1));
				}
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(readTable(c, d, s, target.getName()));
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				restored.setDefinition((String) null);
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var entry : expected.entrySet()) {
					Row row = restored.newRow();
					row.put("id", entry.getKey());
					row.put("payload", entry.getValue());
					restored.getRows().add(row);
				}
				assertEquals(expected.size(), com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, restored,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				Row literal = restored.newRow();
				literal.put("id", 999);
				literal.put("payload", expected.get(3));
				for (var op : registry.createSql(literal, State.Added))
					st.execute(op.getSqlText());
				expected.put(999, literal.get("payload"));
				assertScalarVariantRows(c, d, s, restored, expected);
				var handler = d.getDbDataType(payload).getJdbcTypeHandler();
				for (String container : new String[] { "parse_json('[1,2]')",
						"to_variant_object(named_struct('date',DATE '2026-12-03'))" })
					try (var rs = st.executeQuery("SELECT " + handler.readExpression(container, payload))) {
						assertTrue(rs.next());
						assertNotNull(com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler
								.prepareValue(rs.getString(1), payload));
					}
				System.out.println("LIVE_TYPED_SCALAR_VARIANT=PASS");
			}
		});
	}

	private void assertScalarVariantRows(Connection c, Databricks d, Schema s, Table model,
			Map<Integer, String> expected) {
		Table read = readTable(c, d, s, model.getName());
		read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
		int count = 0;
		for (Row row : read.getRows()) {
			int id = ((Number) row.get("id")).intValue();
			assertTrue(expected.containsKey(id));
			assertEquals(expected.get(id), (String) row.get("payload"), "id=" + id);
			count++;
		}
		assertEquals(expected.size(), count);
	}

	@Test
	void preservesIntervalMapKeysAcrossBatchMergeAndRecreation() throws Exception {
		withSchema((c, d, s) -> {
			String[] qualifiers = { "YEAR", "MONTH", "YEAR TO MONTH", "DAY", "HOUR", "MINUTE", "SECOND", "DAY TO HOUR",
					"DAY TO MINUTE", "DAY TO SECOND", "HOUR TO MINUTE", "HOUR TO SECOND", "MINUTE TO SECOND" };
			String[] keys = { "-2", "2147483647", "-0-1", "-2", "25", "-61", "-0.000001", "-1 02", "-1 02:01",
					"106751991 04:00:54.775807", "26:01", "26:00:00.000001", "-61:00.000001" };
			Table table = new Table("interval_map_keys").setCatalogName(s.getCatalogName()).setSchemaName(s.getName())
					.setDialect(d);
			table.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			Row row = table.newRow();
			row.put("id", 1);
			for (int i = 0; i < qualifiers.length; i++) {
				Column column = new Column("v" + i);
				assertTrue(d.setDbType("MAP<INTERVAL " + qualifiers[i] + ",TIME(6)>", null, null, column));
				table.getColumns().add(column);
				row.put(column, "{\"" + keys[i] + "\":\"23:59:59.999999\"}");
			}
			Column nested = new Column("nested");
			assertTrue(d.setDbType(
					"ARRAY<STRUCT<MiXeD:MAP<INTERVAL SECOND,MAP<INTERVAL YEAR TO MONTH,DECIMAL(38,12)>>,missing:MAP<INTERVAL DAY,STRING>>>",
					null, null, nested));
			table.getColumns().add(nested);
			row.put(nested,
					"[null,{\"MiXeD\":{\"-0.000001\":{\"-0-1\":12345678901234567890123456.123456789012}},\"missing\":null}]");
			table.setPrimaryKey(table.getColumns().getFirst());
			table.getRows().add(row);
			var registry = d.createSqlFactoryRegistry();
			String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, table,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				row.put("v6", "{\"-0.000001\":\"00:00:00.000001\",\"0\":null}");
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, row);
				Row nulls = table.newRow();
				nulls.put("id", 2);
				for (var op : registry.createSql(nulls, State.Added))
					st.execute(op.getSqlText());
				Table multi = table.clone();
				multi.getRows().clear();
				for (int id : new int[] { 3, 4 }) {
					Row item = multi.newRow();
					for (var column : table.getColumns())
						item.put(column.getName(), row.get(column));
					item.put("id", id);
					multi.getRows().add(item);
				}
				for (var node : registry.createSqlNodes(multi, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(c, multi);
				for (String zone : new String[] { "UTC", "Asia/Tokyo" }) {
					st.execute("SET TIME ZONE '" + zone + "'");
					assertNestedJsonRows(c, d, s, table, row, 4);
				}
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(readTable(c, d, s, table.getName()));
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				restored.setDefinition((String) null);
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(row, State.Added))
					st.execute(op.getSqlText());
				assertNestedJsonRows(c, d, s, table, row, 1);
				try (var rs = st.executeQuery(
						"SELECT CAST(v6[CAST(CAST('-0 00:00:00.000001' AS INTERVAL DAY TO SECOND) AS INTERVAL SECOND)] AS STRING),size(v6) FROM "
								+ name)) {
					assertTrue(rs.next());
					assertEquals("00:00:00.000001", rs.getString(1));
					assertEquals(2, rs.getInt(2));
				}
				System.out.println("LIVE_INTERVAL_MAP_KEYS=PASS");
			}
		});
	}

	@Test
	void preservesNestedGeometryAcrossJsonBatchMergeAndRecreation() throws Exception {
		verifyNestedSpatial(false);
	}

	@Test
	void preservesNestedGeographyAcrossJsonBatchMergeAndRecreation() throws Exception {
		verifyNestedSpatial(true);
	}

	private void verifyNestedSpatial(boolean geography) throws Exception {
		withSchema((c, d, s) -> {
			String type = geography ? "GEOGRAPHY(4326)" : "GEOMETRY(3857)";
			String export = geography ? "st_aswkb" : "st_asewkb";
			String ctor = geography ? "st_geogfromtext" : "st_geomfromtext";
			String wkt = geography ? "POINT Z (1.23456789012345 2.34567890123456 100.123456789)"
					: "POINT ZM (1.23456789012345 2.34567890123456 3.45678901234567 4.56789012345678)";
			Table table = new Table("nested_spatial").setCatalogName(s.getCatalogName()).setSchemaName(s.getName())
					.setDialect(d);
			table.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			Column shapes = new Column("shapes"), payload = new Column("payload");
			assertTrue(d.setDbType("ARRAY<" + type + ">", null, null, shapes));
			assertTrue(d.setDbType("STRUCT<MiXeD:ARRAY<MAP<STRING," + type + ">>,byTime:MAP<TIME(3)," + type
					+ ">,duration:INTERVAL SECOND,amount:DECIMAL(38,12)>", null, null, payload));
			table.getColumns().add(shapes);
			table.getColumns().add(payload);
			table.setPrimaryKey(table.getColumns().getFirst());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				String hex;
				try (var rs = st.executeQuery("SELECT hex(" + export + "(" + ctor + "('" + wkt + "'"
						+ (geography ? "" : ",3857") + "),'NDR'))")) {
					assertTrue(rs.next());
					hex = rs.getString(1).toLowerCase(java.util.Locale.ROOT);
				}
				Row row = table.newRow();
				row.put("id", 1);
				row.put(shapes, "[\"" + hex + "\",null]");
				row.put(payload,
						"{\"MiXeD\":[null,{\"point\":\"" + hex + "\",\"missing\":null}],\"byTime\":{\"12:00\":\"" + hex
								+ "\"},\"duration\":\"-0.000001\",\"amount\":12345678901234567890123456.123456789012}");
				table.getRows().add(row);
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, table,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				row.put(shapes, "[null,\"" + hex + "\"]");
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, row);
				Row nulls = table.newRow();
				nulls.put("id", 2);
				for (var op : registry.createSql(nulls, State.Added))
					st.execute(op.getSqlText());
				Table multi = table.clone();
				multi.getRows().clear();
				for (int id : new int[] { 3, 4 }) {
					Row item = multi.newRow();
					item.put("id", id);
					item.put("shapes", row.get(shapes));
					item.put("payload", row.get(payload));
					multi.getRows().add(item);
				}
				for (var node : registry.createSqlNodes(multi, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(c, multi);
				for (String zone : new String[] { "UTC", "Asia/Tokyo" }) {
					st.execute("SET TIME ZONE '" + zone + "'");
					assertNestedJsonRows(c, d, s, table, row, 4);
				}
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(readTable(c, d, s, table.getName()));
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				restored.setDefinition((String) null);
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(row, State.Added))
					st.execute(op.getSqlText());
				assertNestedJsonRows(c, d, s, table, row, 1);
				String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
				try (var rs = st
						.executeQuery("SELECT st_srid(shapes[1]),hex(" + export + "(shapes[1],'NDR')) FROM " + name)) {
					assertTrue(rs.next());
					assertEquals(geography ? 4326 : 3857, rs.getInt(1));
					assertEquals(hex, rs.getString(2).toLowerCase(java.util.Locale.ROOT));
				}
				System.out.println(geography ? "LIVE_NESTED_GEOGRAPHY=PASS" : "LIVE_NESTED_GEOMETRY=PASS");
			}
		});
	}

	@Test
	void preservesNestedIntervalsAcrossBatchMergeAndRecreation() throws Exception {
		withSchema((c, d, s) -> {
			String[] qualifiers = { "YEAR", "MONTH", "YEAR TO MONTH", "DAY", "HOUR", "MINUTE", "SECOND", "DAY TO HOUR",
					"DAY TO MINUTE", "DAY TO SECOND", "HOUR TO MINUTE", "HOUR TO SECOND", "MINUTE TO SECOND" };
			String[] payloads = { "-2", "2147483647", "-0-1", "-2", "25", "-61", "-0.000001", "-1 02", "-1 02:01",
					"106751991 04:00:54.775807", "26:01", "26:00:00.000001", "-61:00.000001" };
			Table table = new Table("nested_intervals").setCatalogName(s.getCatalogName()).setSchemaName(s.getName())
					.setDialect(d);
			table.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			Row row = table.newRow();
			row.put("id", 1);
			for (int i = 0; i < qualifiers.length; i++) {
				Column column = new Column("v" + i);
				assertTrue(d.setDbType("ARRAY<INTERVAL " + qualifiers[i] + ">", null, null, column));
				table.getColumns().add(column);
				row.put(column, "[\"" + payloads[i] + "\",null]");
			}
			Column complex = new Column("complex");
			assertTrue(d.setDbType(
					"STRUCT<MiXeD:ARRAY<MAP<STRING,INTERVAL SECOND>>,byTime:MAP<TIME(3),INTERVAL YEAR TO MONTH>,amount:DECIMAL(38,12)>",
					null, null, complex));
			table.getColumns().add(complex);
			row.put(complex,
					"{\"MiXeD\":[null,{\"negative\":\"-0.000001\",\"missing\":null}],\"byTime\":{\"12:00\":\"-0-1\"},\"amount\":12345678901234567890123456.123456789012}");
			table.setPrimaryKey(table.getColumns().getFirst());
			table.getRows().add(row);
			var registry = d.createSqlFactoryRegistry();
			String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, table,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, row);
				Row nulls = table.newRow();
				nulls.put("id", 2);
				for (var op : registry.createSql(nulls, State.Added))
					st.execute(op.getSqlText());
				Table multi = table.clone();
				multi.getRows().clear();
				for (int id : new int[] { 3, 4 }) {
					Row item = multi.newRow();
					for (var column : table.getColumns())
						item.put(column.getName(), row.get(column));
					item.put("id", id);
					multi.getRows().add(item);
				}
				for (var node : registry.createSqlNodes(multi, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(c, multi);
				for (String zone : new String[] { "UTC", "Asia/Tokyo" }) {
					st.execute("SET TIME ZONE '" + zone + "'");
					assertNestedJsonRows(c, d, s, table, row, 4);
				}
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(readTable(c, d, s, table.getName()));
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				restored.setDefinition((String) null);
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(row, State.Added))
					st.execute(op.getSqlText());
				assertNestedJsonRows(c, d, s, table, row, 1);
				System.out.println("LIVE_NESTED_INTERVAL=PASS");
			}
		});
	}

	private void assertNestedJsonRows(Connection c, Databricks d, Schema s, Table model, Row expected,
			int expectedCount) {
		Table read = readTable(c, d, s, model.getName());
		read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
		int count = 0;
		for (Row actual : read.getRows()) {
			for (var column : model.getColumns()) {
				if (column.getName().equals("id"))
					continue;
				if (((Number) actual.get("id")).intValue() == 2)
					assertNull(actual.get(column.getName()));
				else
					assertEquals(
							com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler
									.prepareValue(expected.get(column), column),
							(Object) actual.get(column.getName()), column.getName());
			}
			count++;
		}
		assertEquals(expectedCount, count);
	}

	@Test
	void preservesGeometrySridAndCoordinatesThroughBinaryTransport() throws Exception {
		verifySpatial(false);
	}

	@Test
	void preservesGeographyCoordinatesThroughBinaryTransport() throws Exception {
		verifySpatial(true);
	}

	private void verifySpatial(boolean geography) throws Exception {
		withSchema((c, d, s) -> {
			String type = geography ? "GEOGRAPHY(4326)" : "GEOMETRY(3857)";
			Table table = new Table("spatial_values").setCatalogName(s.getCatalogName()).setSchemaName(s.getName())
					.setDialect(d);
			table.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			Column shape = new Column("shape");
			assertTrue(d.setDbType(type, null, null, shape));
			table.getColumns().add(shape);
			table.setPrimaryKey(table.getColumns().getFirst());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				String ctor = geography ? "st_geogfromtext" : "st_geomfromtext";
				String export = geography ? "st_aswkb" : "st_asewkb";
				String wkt = geography ? "POINT Z (1.23456789012345 2.34567890123456 100.123456789)"
						: "POINT ZM (1.23456789012345 2.34567890123456 3.45678901234567 4.56789012345678)";
				byte[] bytes;
				try (var rs = st.executeQuery("SELECT hex(" + export + "(" + ctor + "('" + wkt + "'"
						+ (geography ? "" : ",3857") + "),'NDR'))")) {
					assertTrue(rs.next());
					bytes = java.util.HexFormat.of().parseHex(rs.getString(1));
				}
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				Row row = table.newRow();
				row.put("id", 1);
				row.put("shape", bytes);
				table.getRows().add(row);
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, table,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, row);
				Row nullRow = table.newRow();
				nullRow.put("id", 2);
				nullRow.put("shape", null);
				for (var op : registry.createSql(nullRow, State.Added))
					st.execute(op.getSqlText());
				Table read = readTable(c, d, s, table.getName());
				assertEquals(shape.getDataType(), read.getColumns().get("shape").getDataType());
				read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				int count = 0;
				for (Row actual : read.getRows()) {
					if (((Number) actual.get("id")).intValue() == 1)
						assertArrayEquals(bytes, (byte[]) actual.get("shape"));
					else
						assertNull(actual.get("shape"));
					count++;
				}
				assertEquals(2, count);
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(readTable(c, d, s, table.getName()));
				Schema restored = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restoredTable = restored.getTables().getFirst();
				restoredTable.setDefinition((String) null);
				for (var op : registry.createSql(restoredTable, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restoredTable, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(row, State.Added))
					st.execute(op.getSqlText());
				String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
				try (var rs = st.executeQuery("SELECT st_srid(shape),hex(" + export + "(shape,'NDR')) FROM " + name)) {
					assertTrue(rs.next());
					assertEquals(geography ? 4326 : 3857, rs.getInt(1));
					assertArrayEquals(bytes, java.util.HexFormat.of().parseHex(rs.getString(2)));
				}
				System.out.println(geography ? "LIVE_GEOGRAPHY=PASS" : "LIVE_GEOMETRY=PASS");
			}
		});
	}

	@Test
	void preservesNestedTimesThroughJsonBatchMergeAndRecreation() throws Exception {
		withSchema((c, d, s) -> {
			Table table = new Table("nested_times").setCatalogName(s.getCatalogName()).setSchemaName(s.getName())
					.setDialect(d);
			table.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			String[] names = { "times", "payload", "by_name", "by_time", "nested_keys" };
			String[] types = { "ARRAY<TIME(6)>",
					"STRUCT<MiXeD:TIME(3),whole:TIME(0),items:ARRAY<STRUCT<At:TIME(6)>>,amount:DECIMAL(38,12)>",
					"MAP<STRING,TIME(6)>", "MAP<TIME(3),TIME(6)>",
					"ARRAY<STRUCT<MiXeD:MAP<TIME(0),MAP<TIME(3),TIME(6)>>>>" };
			for (int i = 0; i < names.length; i++) {
				Column column = new Column(names[i]);
				assertTrue(d.setDbType(types[i], null, null, column));
				table.getColumns().add(column);
			}
			table.setPrimaryKey(table.getColumns().getFirst());
			Row row = table.newRow();
			row.put("id", 1);
			row.put("times", "[\"23:59:59.999999\",null,\"00:00\"]");
			row.put("payload",
					"{\"MiXeD\":\"12:34:56.123\",\"whole\":\"23:59:59\",\"items\":[{\"At\":\"00:00:00.000001\"},null],\"amount\":12345678901234567890123456.123456789012}");
			row.put("by_name", "{\"first\":\"00:00:00.000001\",\"missing\":null}");
			row.put("by_time", "{\"00:00:00.001\":\"23:59:59.999999\",\"12:00\":null}");
			row.put("nested_keys",
					"[null,{\"MiXeD\":null},{\"MiXeD\":{\"12:00\":{\"00:00:00.001\":\"00:00:00.000001\"}}}]");
			table.getRows().add(row);
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, table,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				row.put("times", "[\"00:00:00.000001\",null]");
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, row);
				String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
				st.execute("INSERT INTO " + name + " VALUES (2,NULL,NULL,NULL,NULL,NULL)");
				for (String zone : new String[] { "UTC", "Asia/Tokyo" }) {
					st.execute("SET TIME ZONE '" + zone + "'");
					Table read = readTable(c, d, s, table.getName());
					read.setRowIteratorHandler(
							new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
					int count = 0;
					for (Row actual : read.getRows()) {
						for (String column : names) {
							if (((Number) actual.get("id")).intValue() == 1)
								assertEquals(
										com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler
												.prepareValue(row.get(column), table.getColumns().get(column)),
										(Object) actual.get(column), column);
							else
								assertNull(actual.get(column));
						}
						count++;
					}
					assertEquals(2, count);
				}
				Table multi = table.clone();
				multi.getRows().clear();
				for (int id : new int[] { 3, 4 }) {
					Row item = multi.newRow();
					for (String column : names)
						item.put(column, row.get(column));
					item.put("id", id);
					multi.getRows().add(item);
				}
				for (var node : registry.createSqlNodes(multi, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(c, multi);
				try (var rs = st.executeQuery("SELECT count(*) FROM " + name
						+ " WHERE id IN (3,4) AND by_time[CAST('00:00:00.001' AS TIME(3))] = TIME'23:59:59.999999'")) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
				st.execute("DELETE FROM " + name + " WHERE id IN (3,4)");
				Schema snapshot = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(readTable(c, d, s, table.getName()));
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().get(table.getName());
				restored.setDefinition((String) null);
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(row, State.Added))
					st.execute(op.getSqlText());
				Table recreated = readTable(c, d, s, table.getName());
				recreated.setRowIteratorHandler(
						new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				int recreatedCount = 0;
				for (Row actual : recreated.getRows()) {
					for (String column : names)
						assertEquals(com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler.prepareValue(
								row.get(column), table.getColumns().get(column)), (Object) actual.get(column));
					recreatedCount++;
				}
				assertEquals(1, recreatedCount);
				System.out.println("LIVE_NESTED_TIME=PASS");
			}
		});
	}

	@Test
	void preservesTimePrecisionAcrossBatchMergeAndXml() throws Exception {
		withSchema((c, d, s) -> {
			Table table = new Table("time_values").setCatalogName(s.getCatalogName()).setSchemaName(s.getName())
					.setDialect(d);
			table.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			for (int precision : new int[] { 0, 3, 6 }) {
				Column column = new Column("t" + precision);
				assertTrue(d.setDbType("TIME(" + precision + ")", null, null, column));
				table.getColumns().add(column);
			}
			table.setPrimaryKey(table.getColumns().getFirst());
			String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				Row row = table.newRow();
				row.put("id", 1);
				row.put("t0", java.time.LocalTime.of(23, 59, 59));
				row.put("t3", java.time.LocalTime.parse("12:34:56.789"));
				row.put("t6", java.time.LocalTime.parse("23:59:59.999999"));
				table.getRows().add(row);
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, table,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				row.put("t6", java.time.LocalTime.parse("00:00:00.000001"));
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, row);
				st.execute("INSERT INTO " + name + " VALUES (2,NULL,NULL,NULL)");
				for (String zone : new String[] { "UTC", "Asia/Tokyo" }) {
					st.execute("SET TIME ZONE '" + zone + "'");
					Table read = readTable(c, d, s, table.getName());
					assertEquals(3L, read.getColumns().get("t3").getLength());
					read.setRowIteratorHandler(
							new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
					int count = 0;
					for (Row actual : read.getRows()) {
						for (int p : new int[] { 0, 3, 6 }) {
							if (((Number) actual.get("id")).intValue() == 1)
								assertEquals((Object) row.get("t" + p), (Object) actual.get("t" + p));
							else
								assertNull(actual.get("t" + p));
						}
						count++;
					}
					assertEquals(2, count);
				}
				Table restored = SchemaUtils
						.readXml(new java.io.StringReader(readTable(c, d, s, table.getName()).asXml()));
				restored.setDefinition((String) null);
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals(6L, readTable(c, d, s, table.getName()).getColumns().get("t6").getLength());
				System.out.println("LIVE_TIME_PRECISION=PASS");
			}
		});
	}

	@Test
	void recreatesVariantMetadataWithoutLossyJsonConversion() throws Exception {
		withSchema((c, d, s) -> {
			Table table = new Table("variant_types").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			Column payload = new Column("payload");
			assertTrue(d.setDbType("VARIANT", null, null, payload));
			table.getColumns().add(payload);
			String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + name
						+ " VALUES (NULL),(parse_json('null')),(CAST(DATE '2026-12-02' AS VARIANT))");
				try (var rs = st.executeQuery(
						"SELECT count_if(payload IS NULL), count_if(is_variant_null(payload)) FROM " + name)) {
					assertTrue(rs.next());
					assertEquals(1, rs.getInt(1));
					assertEquals(1, rs.getInt(2));
				}
				try (var rs = st.executeQuery(
						"SELECT schema_of_variant(payload), schema_of_variant(parse_json(to_json(payload))) FROM "
								+ name + " WHERE schema_of_variant(payload) = 'DATE'")) {
					assertTrue(rs.next());
					assertEquals("DATE", rs.getString(1));
					assertEquals("STRING", rs.getString(2));
				}
				Table read = readTable(c, d, s, table.getName());
				assertEquals("VARIANT", read.getColumns().getFirst().getDataTypeName().toUpperCase(Locale.ROOT));
				Table restored = SchemaUtils.readXml(new java.io.StringReader(read.asXml()));
				restored.setDefinition((String) null);
				assertTrue(d.getDbDataType(payload).getJdbcTypeHandler().readExpression("payload", payload)
						.contains("schema_of_variant"));
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals("VARIANT", readTable(c, d, s, table.getName()).getColumns().getFirst().getDataTypeName()
						.toUpperCase(Locale.ROOT));
				System.out.println("LIVE_VARIANT_METADATA=PASS");
			}
		});
	}

	@Test
	void recreatesLiquidClusteringFromCanonicalMetadata() throws Exception {
		withSchema((c, d, s) -> {
			Table table = new Table("clustered").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			table.getColumns().add(new Column("Id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			table.getColumns().add(new Column("GroupKey").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR));
			table.setClustering(Clustering.byColumns("GroupKey", "Id").setClusteringMethod(ClusteringMethod.LIQUID));
			String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + name + " VALUES (1,'a'),(2,'b')");
				Table read = readTable(c, d, s, table.getName());
				assertNotNull(read.getClustering());
				assertEquals(ClusteringMethod.LIQUID, read.getClustering().getClusteringMethod());
				assertEquals("GroupKey", read.getClustering().getColumns().getFirst().getName());
				Table restored = SchemaUtils.readXml(new java.io.StringReader(read.asXml()));
				restored.setDefinition((String) null);
				st.execute("DROP TABLE " + name);
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals(2, readTable(c, d, s, table.getName()).getClustering().getColumns().size());
				Table automatic = new Table("auto_clustered").setCatalogName(s.getCatalogName())
						.setSchemaName(s.getName());
				automatic.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
				automatic.setClustering(Clustering.automatic());
				for (var op : registry.createSql(automatic, SqlType.CREATE))
					st.execute(op.getSqlText());
				Table automaticRead = readTable(c, d, s, "auto_clustered");
				assertEquals(ClusteringMode.AUTO, automaticRead.getClustering().getClusteringMode());
				Table automaticRestored = SchemaUtils.readXml(new java.io.StringReader(automaticRead.asXml()));
				automaticRestored.setDefinition((String) null);
				for (var op : registry.createSql(automaticRestored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(automaticRestored, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertEquals(ClusteringMode.AUTO,
						readTable(c, d, s, "auto_clustered").getClustering().getClusteringMode());
				System.out.println("LIVE_LIQUID_CLUSTERING=PASS");
			}
		});
	}

	@Test
	void refreshesAndRecreatesStreamingTableDefinitions() throws Exception {
		withSchema((c, d, s) -> {
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(600);
				st.execute("CREATE TABLE " + q + ".stream_source (id INT) USING DELTA");
				st.execute("INSERT INTO " + q + ".stream_source VALUES (1)");
				st.execute("CREATE STREAMING TABLE " + q + ".stream_target AS SELECT id FROM STREAM " + q
						+ ".stream_source");
				assertStreamingCount(st, q, 1);
				st.execute("INSERT INTO " + q + ".stream_source VALUES (2)");
				st.execute("REFRESH STREAMING TABLE " + q + ".stream_target");
				assertStreamingCount(st, q, 2);
				Table read = readTable(c, d, s, "stream_target");
				assertEquals("STREAMING_TABLE", read.getSpecifics().get("databricks.table_type"));
				assertFalse(read.getDefinition().isEmpty());
				Table restored = SchemaUtils.readXml(new java.io.StringReader(read.asXml()));
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertStreamingCount(st, q, 2);
				System.out.println("LIVE_STREAMING_TABLE=PASS");
			}
		});
	}

	private static void assertStreamingCount(Statement statement, String schema, int expected) throws SQLException {
		try (var rs = statement.executeQuery("SELECT count(*) FROM " + schema + ".stream_target")) {
			assertTrue(rs.next());
			assertEquals(expected, rs.getInt(1));
		}
	}

	@Test
	void recreatesInformationalUniqueWithNullableColumns() throws Exception {
		withSchema((c, d, s) -> {
			assertTrue(d.supportsUniqueConstraints());
			Table table = new Table("unique_target");
			s.getTables().add(table);
			table.getColumns().add(new Column("a").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			table.getColumns().add(new Column("b").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			table.getConstraints().addUniqueConstraint("target_uq", table.getColumns()).setEnforced(false);
			String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
			try (var st = c.createStatement()) {
				for (var op : d.createSqlFactoryRegistry().createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				// Informational uniqueness must neither imply NOT NULL nor reject duplicates.
				st.execute("INSERT INTO " + name + " VALUES (1,2),(1,2),(NULL,NULL),(NULL,NULL)");
				var reader = d.getCatalogReader().getSchemaReader();
				reader.setCatalogName(s.getCatalogName());
				reader.setSchemaName(s.getName());
				Schema restored = SchemaUtils
						.readXml(new java.io.StringReader(reader.getAllFull(c).getFirst().asXml()));
				var restoredTable = restored.getTables().get(table.getName());
				var unique = (UniqueConstraint) restoredTable.getConstraints().get("target_uq");
				assertNotNull(unique);
				assertFalse(unique.isPrimaryKey());
				assertEquals(Boolean.FALSE, unique.getEnforced());
				assertEquals(2, unique.getColumns().size());
				assertFalse(restoredTable.getColumns().get("a").isNotNull());
				// Force canonical-model generation rather than replaying SHOW CREATE TABLE.
				restoredTable.setDefinition((String) null);
				st.execute("DROP TABLE " + name);
				for (var op : restored.getDialect().createSqlFactoryRegistry().createSql(restoredTable, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + name + " VALUES (NULL,NULL),(NULL,NULL)");
				try (var rs = st.executeQuery("SELECT count(*) FROM " + name)) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
			}
		});
	}

	@Test
	void appliesSchemaDifferencesWithoutNamespaceRecreation() throws Exception {
		withSchema((c, d, s) -> {
			Schema before = new Schema(s.getName()).setCatalogName(s.getCatalogName()).setDialect(d);
			Table table = new Table("schema_diff_data");
			before.getTables().add(table);
			table.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			Table obsolete = new Table("schema_diff_obsolete");
			before.getTables().add(obsolete);
			obsolete.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			Function function = new Function("schema_diff_function");
			before.getFunctions().add(function);
			function.setDefinition("CREATE FUNCTION " + q + ".schema_diff_function() RETURNS INT RETURN 1");
			View view = new View("schema_diff_view");
			view.setStatement("SELECT id FROM " + q + ".schema_diff_data");
			before.getViews().add(view);
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				for (Table t : before.getTables())
					for (var op : registry.createSql(t, SqlType.CREATE))
						st.execute(op.getSqlText());
				for (var op : registry.createSql(function, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(view, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + q + ".schema_diff_data VALUES (7)");
				Schema after = before.clone().setRemarks("schema diff: it's \\ preserved");
				after.getTables().get("schema_diff_data").getColumns()
						.add(new Column("extra").setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT));
				after.getTables().remove("schema_diff_obsolete");
				Table added = new Table("schema_diff_added");
				after.getTables().add(added);
				added.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
				Function countAdded = new Function("schema_diff_count_added");
				after.getFunctions().add(countAdded);
				countAdded.setDefinition("CREATE FUNCTION " + q
						+ ".schema_diff_count_added() RETURNS BIGINT RETURN (SELECT count(*) FROM " + q
						+ ".schema_diff_added)");
				after.getFunctions().getFirst()
						.setDefinition("CREATE FUNCTION " + q + ".schema_diff_function() RETURNS INT RETURN 2");
				after.getViews().getFirst().setStatement("SELECT id + 1 AS id FROM " + q + ".schema_diff_data");
				var operations = registry.createSql(before.diff(after), SqlType.ALTER);
				assertEquals(7, operations.size());
				for (var op : operations) {
					assertFalse(op.getSqlText().contains("DROP SCHEMA"));
					assertFalse(op.getSqlText().contains("CREATE SCHEMA"));
					st.execute(op.getSqlText());
				}
				try (var rs = st.executeQuery("SELECT id,extra," + q + ".schema_diff_function()," + q
						+ ".schema_diff_count_added() FROM " + q + ".schema_diff_data")) {
					assertTrue(rs.next());
					assertEquals(7, rs.getInt(1));
					assertNull(rs.getObject(2));
					assertEquals(2, rs.getInt(3));
					assertEquals(0L, rs.getLong(4));
					assertFalse(rs.next());
				}
				try (var rs = st.executeQuery("SELECT id FROM " + q + ".schema_diff_view")) {
					assertTrue(rs.next());
					assertEquals(8, rs.getInt(1));
				}
				var reader = d.getCatalogReader().getSchemaReader();
				reader.setCatalogName(s.getCatalogName());
				reader.setSchemaName(s.getName());
				assertEquals(after.getRemarks(), reader.getAll(c).getFirst().getRemarks());
				var tables = reader.getTableReader();
				tables.setCatalogName(s.getCatalogName());
				tables.setSchemaName(s.getName());
				assertEquals(Set.of("schema_diff_data", "schema_diff_added"),
						tables.getAll(c).stream().map(Table::getName).collect(java.util.stream.Collectors.toSet()));
				Schema cleared = after.clone().setRemarks(null);
				for (var op : registry.createSql(after.diff(cleared), SqlType.ALTER))
					st.execute(op.getSqlText());
				assertNull(reader.getAll(c).getFirst().getRemarks());
				System.out.println("LIVE_SCHEMA_DIFFERENCES=PASS");
			}
		});
	}

	@Test
	void recreatesSchemaAndPreservesMetadata() throws Exception {
		withSchema((c, d, s) -> {
			try (var st = c.createStatement()) {
				String q = d.getObjectFullName(s.getCatalogName(), s.getName());
				st.execute("CREATE TABLE " + q
						+ ".parent (id BIGINT NOT NULL, CONSTRAINT parent_pk PRIMARY KEY(id) NOT ENFORCED) USING DELTA");
				st.execute("CREATE TABLE " + q
						+ ".child (id BIGINT NOT NULL, parent_id BIGINT, text STRING COMMENT 'text', at TIMESTAMP_NTZ, amount DECIMAL(38,12), payload STRUCT<MiXeD:ARRAY<INT>>, CONSTRAINT child_pk PRIMARY KEY(id) NOT ENFORCED, CONSTRAINT child_fk FOREIGN KEY(parent_id) REFERENCES "
						+ q + ".parent(id) NOT ENFORCED) USING DELTA");
				st.execute("CREATE VIEW " + q + ".v (other_id COMMENT 'alias') AS SELECT id FROM " + q + ".child");
				var sr = d.getCatalogReader().getSchemaReader();
				sr.setCatalogName(s.getCatalogName());
				sr.setSchemaName(s.getName());
				var model = sr.getAllFull(c).getFirst();
				assertEquals(2, model.getTables().size());
				assertEquals(1, model.getViews().size());
				assertEquals(1, model.getTables().get("child").getConstraints().getForeignKeyConstraints().size());
				assertNotNull(model.getTables().get("child").getPrimaryKeyConstraint());
				Schema restored = SchemaUtils.readXml(new java.io.StringReader(model.asXml()));
				assertInstanceOf(Databricks14_1.class, restored.getDialect());
				var operations = restored.getDialect().createSqlFactoryRegistry().createSql(restored, SqlType.CREATE);
				st.execute("DROP VIEW " + q + ".v");
				st.execute("DROP TABLE " + q + ".child");
				st.execute("DROP TABLE " + q + ".parent");
				for (var op : operations)
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT count(*) FROM " + q + ".v")) {
					assertTrue(rs.next());
					assertEquals(0, rs.getLong(1));
				}
				assertEquals("TIMESTAMP_NTZ", model.getTables().get("child").getColumns().get("at").getDataTypeName());
				System.out.println("LIVE_SCHEMA_ROUND_TRIP=PASS");
			}
		});
	}

	@Test
	void probesServerFeaturesAndNativeJdbcTypes() throws Exception {
		withSchema((c, d, s) -> {
			try (var st = c.createStatement()) {
				try (var rs = st.executeQuery("SELECT current_version().dbr_version,current_version().dbsql_version")) {
					assertTrue(rs.next());
					System.out.println("DBR_VERSION=" + rs.getString(1));
					System.out.println("DBSQL_VERSION=" + rs.getString(2));
				}
				try (var rs = st.executeQuery(
						"SELECT array(1,2), map('a',1), named_struct('x',1), timestamp_ntz'2024-01-02 03:04:05.123456', timestamp'2024-01-02 03:04:05.123456'")) {
					assertTrue(rs.next());
					for (int i = 1; i <= 5; i++)
						System.out.println("JDBC_TYPE_" + i + "=" + rs.getObject(i).getClass().getName() + " text="
								+ rs.getString(i));
				}
				String q = d.getObjectFullName(s.getCatalogName(), s.getName());
				st.execute("CREATE FUNCTION " + q
						+ ".plus_one(x INT DEFAULT 1 COMMENT 'argument') RETURNS INT LANGUAGE SQL DETERMINISTIC RETURN x+1");
				try (var rs = st.executeQuery(
						"SELECT routine_definition FROM system.information_schema.routines WHERE routine_catalog="
								+ d.toStringLiteral(s.getCatalogName()) + " AND routine_schema="
								+ d.toStringLiteral(s.getName()))) {
					assertTrue(rs.next());
					System.out.println("FUNCTION_DEFINITION=" + rs.getString(1));
				}
				try (var rs = st.executeQuery("DESCRIBE FUNCTION EXTENDED " + q + ".plus_one")) {
					while (rs.next()) {
						String line = rs.getString(1);
						if (line.startsWith("Input:") || line.startsWith("Returns:"))
							System.out.println("FUNCTION_DESCRIBE=" + line);
					}
				}
				var fr = d.getCatalogReader().getSchemaReader().getFunctionReader();
				fr.setCatalogName(s.getCatalogName());
				fr.setSchemaName(s.getName());
				var f = fr.getAllFull(c).getFirst();
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(f, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(f, SqlType.CREATE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT " + q + ".plus_one()")) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
				System.out.println("LIVE_FEATURE_PROBE=PASS");
			}
		});
	}

	@Test
	void transfersScalarAndNestedValuesAndExecutesMutations() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("values_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.setDialect(d);
			t.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT).setNullable(false));
			t.getColumns().add(new Column("text").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR));
			t.getColumns().add(new Column("bytes").setDataType(com.sqlapp.data.db.datatype.DataType.VARBINARY));
			t.getColumns().add(new Column("amount").setDataType(com.sqlapp.data.db.datatype.DataType.DECIMAL)
					.setLength(38).setScale(12));
			Column at = new Column("at");
			d.setDbType("TIMESTAMP_NTZ", null, null, at);
			t.getColumns().add(at);
			Column nested = new Column("nested");
			d.setDbType("STRUCT<Mixed:ARRAY<DECIMAL(38,12)>,stamp:TIMESTAMP_NTZ,missing:STRING>", null, null, nested);
			t.getColumns().add(nested);
			t.setPrimaryKey(t.getColumns().getFirst());
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				for (var op : registry.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				Row r = t.newRow();
				r.put("id", 1L);
				r.put("text", "O'Brien\\path\n東京\0");
				r.put("bytes", new byte[] { 0, (byte) 255, (byte) 128, 39, 92 });
				r.put("amount", new java.math.BigDecimal("12345678901234567890123456.123456789012"));
				r.put("at", java.sql.Timestamp.valueOf("2024-01-02 03:04:05.123456"));
				r.put("nested",
						"{\"Mixed\":[12345678901234567890123456.123456789012,null],\"stamp\":\"2024-01-02T03:04:05.123456\",\"missing\":null}"
								.replace("\\\"", "\""));
				t.getRows().add(r);
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, t,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				var read = readTable(c, d, s, "values_test");
				read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				var readIterator = read.getRows().iterator();
				Row actual = readIterator.next();
				assertEquals((Object) r.get("text"), (Object) actual.get("text"));
				assertArrayEquals((byte[]) r.get("bytes"), (byte[]) actual.get("bytes"));
				assertEquals((Object) r.get("amount"), (Object) actual.get("amount"));
				assertEquals(((Timestamp) r.get("at")).toLocalDateTime(), (Object) actual.get("at"));
				assertTrue(actual.get("nested").toString().contains("12345678901234567890123456.123456789012"));
				assertTrue(actual.get("nested").toString().contains(".123456"));
				assertTrue(actual.get("nested").toString().contains("\"missing\":null"));
				assertFalse(readIterator.hasNext());
				r.put("text", "merged");
				for (var node : registry.createSqlNodes(t, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, r);
				try (var rs = st.executeQuery("SELECT text FROM "
						+ d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName()))) {
					assertTrue(rs.next());
					assertEquals("merged", rs.getString(1));
				}
				r.put("id", 2L);
				r.put("text", "merge insert");
				for (var node : registry.createSqlNodes(t, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, r);
				for (var node : registry.createSqlNodes(t, SqlType.DELETE))
					d.createJdbcHandler(node).execute(c, r);
				r.put("id", 1L);
				r.put("text", "updated");
				for (var node : registry.createSqlNodes(t, SqlType.UPDATE))
					d.createJdbcHandler(node).execute(c, r);
				try (var rs = st.executeQuery("SELECT text FROM "
						+ d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName()))) {
					assertTrue(rs.next());
					assertEquals("updated", rs.getString(1));
				}
				for (var node : registry.createSqlNodes(t, SqlType.DELETE))
					d.createJdbcHandler(node).execute(c, r);
				try (var rs = st.executeQuery("SELECT count(*) FROM "
						+ d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName()))) {
					assertTrue(rs.next());
					assertEquals(0, rs.getLong(1));
				}
				System.out.println("LIVE_VALUES_AND_MUTATIONS=PASS");
			}
		});
	}

	@Test
	void generatesAndReadsIdentityAndGeneratedColumns() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("identity_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.setDialect(d);
			t.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT)
					.setIdentity(true).setIdentityStartValue(10).setIdentityStep(2));
			t.getColumns().add(new Column("base").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			t.getColumns().add(
					new Column("derived").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setFormula("base + 1"));
			try (var st = c.createStatement()) {
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				Row row = t.newRow();
				row.put("base", 7);
				t.getRows().add(row);
				for (var node : registry.createSqlNodes(t, SqlType.INSERT))
					d.createJdbcHandler(node).execute(c, row);
				var model = readTable(c, d, s, "identity_test");
				assertTrue(model.getColumns().get("id").isIdentity());
				assertEquals(10L, model.getColumns().get("id").getIdentityStartValue());
				assertEquals(2L, model.getColumns().get("id").getIdentityStep());
				assertNotNull(model.getColumns().get("derived").getFormula());
				try (var rs = st.executeQuery("SELECT id,derived FROM "
						+ d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName()))) {
					assertTrue(rs.next());
					assertEquals(10, rs.getLong(1));
					assertEquals(8, rs.getInt(2));
				}
				System.out.println("LIVE_IDENTITY_AND_GENERATION=PASS");
			}
		});
	}

	@Test
	void addsAndAltersColumnsThroughSchemaDifferences() throws Exception {
		withSchema((c, d, s) -> {
			Table before = new Table("alter_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			before.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				for (var op : registry.createSql(before, SqlType.CREATE))
					st.execute(op.getSqlText());
				Table after = before.clone();
				after.getColumns().add(new Column("extra").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR)
						.setRemarks("comment"));
				for (var op : registry.createSql(before.diff(after), SqlType.ALTER))
					st.execute(op.getSqlText());
				Table changed = after.clone();
				changed.getColumns().get("extra").setRemarks("changed");
				changed.setRemarks("table comment");
				for (var op : registry.createSql(after.diff(changed), SqlType.ALTER))
					st.execute(op.getSqlText());
				var read = readTable(c, d, s, "alter_test");
				assertEquals("changed", read.getColumns().get("extra").getRemarks());
				assertEquals("table comment", read.getRemarks());
				System.out.println("LIVE_ALTER=PASS");
			}
		});
	}

	@Test
	void preservesTemporalValuesAcrossSessionTimeZones() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("temporal_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.setDialect(d);
			for (String[] spec : new String[][] { { "stamp", "TIMESTAMP" }, { "local", "TIMESTAMP_NTZ" },
					{ "day", "DATE" } }) {
				Column col = new Column(spec[0]);
				d.setDbType(spec[1], null, null, col);
				t.getColumns().add(col);
			}
			Row row = t.newRow();
			row.put("stamp", java.time.Instant.parse("1969-12-31T23:59:59.999999Z"));
			row.put("local", java.time.LocalDateTime.parse("2024-01-02T03:04:05.123456"));
			row.put("day", java.time.LocalDate.of(1500, 1, 2));
			t.getRows().add(row);
			try (var st = c.createStatement()) {
				var reg = d.createSqlFactoryRegistry();
				for (var op : reg.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, t, com.sqlapp.jdbc.bulk.BulkOption.defaults());
				for (String zone : List.of("UTC", "America/Los_Angeles", "Asia/Tokyo")) {
					st.execute("SET TIME ZONE " + d.toStringLiteral(zone));
					var read = readTable(c, d, s, "temporal_test");
					read.setRowIteratorHandler(
							new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
					var iterator = read.getRows().iterator();
					Row got = iterator.next();
					for (String name : List.of("stamp", "local", "day"))
						assertEquals((Object) row.get(name), (Object) got.get(name), name + " " + zone);
					assertFalse(iterator.hasNext());
				}
				System.out.println("LIVE_TEMPORAL_TIMEZONES=PASS");
			}
		});
	}

	@Test
	void createsDefaultsAndMaterializedViewDefinitions() throws Exception {
		withSchema((c, d, s) -> {
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			Table t = new Table("defaults_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			t.getColumns().add(
					new Column("value").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setDefaultValue("42"));
			try (var st = c.createStatement()) {
				var reg = d.createSqlFactoryRegistry();
				for (var op : reg.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + q + ".defaults_test(id) VALUES (1)");
				try (var rs = st.executeQuery("SELECT value FROM " + q + ".defaults_test")) {
					assertTrue(rs.next());
					assertEquals(42, rs.getInt(1));
				}
				var read = readTable(c, d, s, "defaults_test");
				assertEquals("42", read.getColumns().get("value").getDefaultValue());
				try {
					st.execute("CREATE MATERIALIZED VIEW " + q + ".mv AS SELECT id FROM " + q + ".defaults_test");
				} catch (SQLException ex) {
					if ("0A000".equals(ex.getSQLState())) {
						System.out.println("LIVE_MVIEW=UNAVAILABLE_ON_TARGET");
						return;
					}
					throw ex;
				}
				var mr = d.getCatalogReader().getSchemaReader().getMviewReader();
				mr.setCatalogName(s.getCatalogName());
				mr.setSchemaName(s.getName());
				mr.setObjectName("mv");
				var mv = mr.getAllFull(c).getFirst();
				assertFalse(mv.getDefinition().isEmpty());
				assertEquals(1, mv.getColumns().size());
				var ddl = reg.createSql(mv, SqlType.CREATE);
				for (var op : reg.createSql(mv, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : ddl)
					st.execute(op.getSqlText());
				System.out.println("LIVE_DEFAULTS_AND_MVIEW=PASS");
			}
		});
	}

	@Test
	void supportsCommonPagingCommentsConstraintsAndStatistics() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("common_api").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			var reg = d.createSqlFactoryRegistry();
			String name = d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName());
			try (var st = c.createStatement()) {
				for (var op : reg.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + name + " VALUES (1),(2),(3)");
				t.setRemarks("O'Brien\\path");
				for (var op : reg.createSql(t, SqlType.SET_COMMENT))
					st.execute(op.getSqlText());
				t.getColumns().getFirst().setRemarks("identifier");
				for (var op : reg.createSql(t.getColumns().getFirst(), SqlType.SET_COMMENT))
					st.execute(op.getSqlText());
				var read = readTable(c, d, s, t.getName());
				assertEquals(t.getRemarks(), read.getRemarks());
				assertEquals("identifier", read.getColumns().getFirst().getRemarks());
				t.setPrimaryKey("common_pk", t.getColumns().getFirst());
				for (var op : reg.createSql(t.getPrimaryKeyConstraint(), SqlType.CREATE))
					st.execute(op.getSqlText());
				assertNotNull(readTable(c, d, s, t.getName()).getPrimaryKeyConstraint());
				for (var op : reg.createSql(t.getPrimaryKeyConstraint(), SqlType.DROP))
					st.execute(op.getSqlText());
				// State-based literal migration uses the same table/column model as normal
				// CRUD.
				Row added = t.newRow();
				added.put("id", 4);
				t.getRows().add(added);
				for (var op : reg.createSql(added, State.Added))
					st.execute(op.getSqlText());
				for (var op : reg.createSql(added, State.Deleted))
					st.execute(op.getSqlText());
				Table checked = new Table("checked").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
				checked.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
				checked.getConstraints().addCheckConstraint("positive", "id > 0");
				for (var op : reg.createSql(checked, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertThrows(SQLException.class, () -> st.execute("INSERT INTO "
						+ d.getObjectFullName(checked.getCatalogName(), checked.getSchemaName(), checked.getName())
						+ " VALUES (-1)"));
				for (var op : reg.createSql(t, SqlType.ANALYZE))
					st.execute(op.getSqlText());
				Map<String, Object> p = new HashMap<>();
				p.put("id", null);
				for (String suffix : List.of("_neq", "_gt", "_lt", "_gte", "_lte"))
					p.put("id" + suffix, null);
				p.put("_countSql", false);
				p.put("_row", 1);
				p.put("_offset", 1);
				p.put("_orderBy", "id");
				// Execute through the typed high-level handler so parameter markers remain
				// bound.
				List<Integer> ids = new ArrayList<>();
				var handler = d.createJdbcHandler(reg.createSqlNodes(t, SqlType.SELECT_FOR_APP).getFirst(),
						rs -> ids.add(rs.getInt("id")));
				handler.execute(c, p);
				assertEquals(List.of(2), ids);
				for (var op : reg.createSql(t, SqlType.TRUNCATE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT count(*) FROM " + name)) {
					assertTrue(rs.next());
					assertEquals(0, rs.getInt(1));
				}
				Row reinserted = t.newRow();
				reinserted.put("id", 5);
				for (var op : reg.createSql(reinserted, State.Added))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT id FROM " + name)) {
					assertTrue(rs.next());
					assertEquals(5, rs.getInt(1));
					assertFalse(rs.next());
				}
				for (var op : reg.createSql(t, SqlType.DROP))
					st.execute(op.getSqlText());
				var remaining = d.getCatalogReader().getSchemaReader().getTableReader();
				remaining.setCatalogName(t.getCatalogName());
				remaining.setSchemaName(t.getSchemaName());
				remaining.setObjectName(t.getName());
				assertTrue(remaining.getAllFull(c).isEmpty());
				System.out.println("LIVE_COMMON_API=PASS");
			}
		});
	}

	@Test
	void bulkUpsertStagesValidatesMergesAndCleansUp() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("bulk_target").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			t.getColumns().add(new Column("value").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR));
			t.getColumns().add(new Column("bytes").setDataType(com.sqlapp.data.db.datatype.DataType.VARBINARY));
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			var option = com.sqlapp.jdbc.bulk.BulkUpsertOption.builder().useTransaction(false).keyColumn("id")
					.stagingTableName("owned_stage").build();
			var executor = com.sqlapp.jdbc.bulk.BulkUpsertResolver.resolve(d);
			try (var st = c.createStatement()) {
				for (var op : d.createSqlFactoryRegistry().createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + q + ".bulk_target VALUES (1,'old',X'00')");
				for (int id : List.of(1, 2)) {
					Row row = t.newRow();
					row.put("id", id);
					row.put("value", "O'Brien");
					row.put("bytes", new byte[] { 0, (byte) 255 });
					t.getRows().add(row);
				}
				long affected = executor.execute(c, t, option);
				assertEquals(2, affected);
				st.execute("CREATE TABLE " + q + ".owned_stage (sentinel INT) USING DELTA");
				assertThrows(SQLException.class, () -> executor.execute(c, t, option));
				try (var rs = st.executeQuery("SELECT count(*) FROM " + q + ".owned_stage")) {
					assertTrue(rs.next());
					assertEquals(0, rs.getInt(1));
				}
				st.execute("DROP TABLE " + q + ".owned_stage");
				try (var rs = st.executeQuery(
						"SELECT count(*) FROM " + q + ".bulk_target WHERE value='O\\'Brien' AND hex(bytes)='00FF'")) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
				// A duplicate source must fail during staging, before changing target values.
				Row duplicate = t.newRow();
				duplicate.put("id", 1);
				duplicate.put("value", "bad");
				t.getRows().add(duplicate);
				assertThrows(IllegalArgumentException.class, () -> executor.execute(c, t, option));
				try (var rs = st.executeQuery("SHOW TABLES IN " + q + " LIKE 'owned_stage'")) {
					assertFalse(rs.next());
				}
				t.getRows().clear();
				Row only = t.newRow();
				only.put("id", 1);
				only.put("value", "updated");
				t.getRows().add(only);
				executor.execute(c, t, com.sqlapp.jdbc.bulk.BulkUpsertOption.builder().useTransaction(false)
						.keyColumn("id").insertWhenNotMatched(false).updateColumn("value").build());
				try (var rs = st.executeQuery("SELECT value,hex(bytes) FROM " + q + ".bulk_target WHERE id=1")) {
					assertTrue(rs.next());
					assertEquals("updated", rs.getString(1));
					assertEquals("00FF", rs.getString(2));
				}
				only.put("id", 3);
				only.put("value", "inserted");
				executor.execute(c, t, com.sqlapp.jdbc.bulk.BulkUpsertOption.builder().useTransaction(false)
						.keyColumn("id").updateWhenMatched(false).build());
				try (var rs = st.executeQuery("SELECT count(*) FROM " + q + ".bulk_target")) {
					assertTrue(rs.next());
					assertEquals(3, rs.getInt(1));
				}
				t.setPrimaryKey("model_key", t.getColumns().get("id"));
				only.put("value", "row updated");
				for (var op : d.createSqlFactoryRegistry().createSql(only, State.Modified))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT value FROM " + q + ".bulk_target WHERE id=3")) {
					assertTrue(rs.next());
					assertEquals("row updated", rs.getString(1));
				}
				System.out.println("LIVE_BULK_UPSERT=PASS");
			}
		});
	}

	@Test
	void recreatesSqlTableFunctionsWithDefaultsAndResultComments() throws Exception {
		withSchema((c, d, s) -> {
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			try (var st = c.createStatement()) {
				st.execute("CREATE FUNCTION " + q
						+ ".table_function(x INT DEFAULT 3 COMMENT 'input') RETURNS TABLE (`MiXeD` INT COMMENT 'result', txt STRING) LANGUAGE SQL RETURN SELECT x, 'text'");
				st.execute("CREATE FUNCTION " + q
						+ ".quoted_function(`a b` STRING DEFAULT 'O\\'Brien' COMMENT 'parameter') RETURNS STRING LANGUAGE SQL RETURN `a b`");
				st.execute("CREATE FUNCTION " + q
						+ ".nested_function(x STRUCT<InputField:INT>) RETURNS STRUCT<OutputField:INT> LANGUAGE SQL RETURN named_struct('OutputField', x.InputField)");
				var reader = d.getCatalogReader().getSchemaReader();
				reader.setCatalogName(s.getCatalogName());
				reader.setSchemaName(s.getName());
				Schema model = reader.getAllFull(c).getFirst();
				Function function = model.getFunctions().get("table_function");
				assertEquals(FunctionType.Table, function.getFunctionType());
				assertEquals("3", function.getArguments().getFirst().getDefaultValue());
				assertEquals("input", function.getArguments().getFirst().getRemarks());
				assertEquals("result", function.getReturning().getTable().getColumns().get("MiXeD").getRemarks());
				Schema restored = SchemaUtils.readXml(new java.io.StringReader(model.asXml()));
				Function copy = restored.getFunctions().get("table_function");
				assertTrue(copy.getDefinition() == null || copy.getDefinition().isEmpty());
				Function quoted = restored.getFunctions().get("quoted_function");
				Function nested = restored.getFunctions().get("nested_function");
				assertEquals(model.getFunctions().get("nested_function").getReturning().getDataTypeName(),
						nested.getReturning().getDataTypeName());
				for (var op : d.createSqlFactoryRegistry().createSql(nested, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : d.createSqlFactoryRegistry().createSql(nested, SqlType.CREATE))
					st.execute(op.getSqlText());
				try (var rs = st
						.executeQuery("SELECT to_json(" + q + ".nested_function(named_struct('InputField',7)))")) {
					assertTrue(rs.next());
					assertEquals("{\"OutputField\":7}", rs.getString(1));
				}
				for (var op : d.createSqlFactoryRegistry().createSql(quoted, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : d.createSqlFactoryRegistry().createSql(quoted, SqlType.CREATE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT " + q + ".quoted_function()")) {
					assertTrue(rs.next());
					assertEquals("O'Brien", rs.getString(1));
				}
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(copy, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(copy, SqlType.CREATE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT * FROM " + q + ".table_function()")) {
					assertTrue(rs.next());
					assertEquals(3, rs.getInt("MiXeD"));
					assertEquals("text", rs.getString("txt"));
					assertFalse(rs.next());
				}
				copy.setStatement("SELECT x + 1, 'replaced'");
				for (var op : registry.createSql(copy, State.Modified))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT * FROM " + q + ".table_function()")) {
					assertTrue(rs.next());
					assertEquals(4, rs.getInt("MiXeD"));
					assertEquals("replaced", rs.getString("txt"));
				}
				System.out.println("LIVE_SQL_TABLE_FUNCTION=PASS");
			}
		});
	}

	@Test
	void altersViewsAndMergesTablesThroughCommonFactories() throws Exception {
		withSchema((c, d, s) -> {
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				View before = new View("alter_view");
				before.setCatalogName(s.getCatalogName()).setSchemaName(s.getName()).setStatement("SELECT 1 AS id");
				for (var op : registry.createSql(before, SqlType.CREATE))
					st.execute(op.getSqlText());
				View after = (View) before.clone();
				after.setName("renamed_view").setStatement("SELECT 2 AS id").setRemarks("changed");
				for (var op : registry.createSql(before.diff(after), SqlType.ALTER))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT id FROM " + q + ".renamed_view")) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
				Table target = new Table("merge_target").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
				target.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
				target.getColumns().add(new Column("value").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR));
				for (var op : registry.createSql(target, SqlType.CREATE))
					st.execute(op.getSqlText());
				Table source = target.clone().setName("merge_source");
				for (var op : registry.createSql(source, SqlType.CREATE))
					st.execute(op.getSqlText());
				target.setPrimaryKey("matching_key", target.getColumns().getFirst());
				st.execute("INSERT INTO " + q + ".merge_target VALUES (1,'old')");
				st.execute("INSERT INTO " + q + ".merge_source VALUES (1,'new'),(2,'inserted')");
				registry.getTableOptions().setTempTableName(t -> "merge_source");
				for (var op : registry.createSql(target, SqlType.MERGE_TABLE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT value FROM " + q + ".merge_target ORDER BY id")) {
					assertTrue(rs.next());
					assertEquals("new", rs.getString(1));
					assertTrue(rs.next());
					assertEquals("inserted", rs.getString(1));
					assertFalse(rs.next());
				}
				System.out.println("LIVE_VIEW_ALTER_AND_MERGE_TABLE=PASS");
			}
		});
	}

	@Test
	void preservesAllIntervalQualifiersAcrossTypedBatchAndMerge() throws Exception {
		withSchema((c, d, s) -> {
			String[] qualifiers = { "YEAR", "MONTH", "YEAR TO MONTH", "DAY", "HOUR", "MINUTE", "SECOND", "DAY TO HOUR",
					"DAY TO MINUTE", "DAY TO SECOND", "HOUR TO MINUTE", "HOUR TO SECOND", "MINUTE TO SECOND" };
			Object[] values = { java.time.Period.ofYears(-2), java.time.Period.ofMonths(-14),
					java.time.Period.ofMonths(-1), java.time.Duration.ofDays(-2), java.time.Duration.ofHours(25),
					java.time.Duration.ofMinutes(-61), java.time.Duration.ofNanos(-1000),
					java.time.Duration.ofHours(-26), java.time.Duration.ofMinutes(-1561),
					java.time.Duration.ofDays(-1).minusNanos(1000), java.time.Duration.ofMinutes(1561),
					java.time.Duration.ofHours(26).plusNanos(1000),
					java.time.Duration.ofMinutes(-61).minusNanos(1000) };
			Table table = new Table("interval_values").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			table.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			for (int i = 0; i < qualifiers.length; i++) {
				Column column = new Column("v" + i);
				assertTrue(d.setDbType("INTERVAL " + qualifiers[i], null, null, column));
				table.getColumns().add(column);
			}
			Row row = table.newRow();
			row.put("id", 1);
			for (int i = 0; i < values.length; i++)
				row.put("v" + i, values[i]);
			table.getRows().add(row);
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				for (var operation : registry.createSql(table, SqlType.CREATE))
					st.execute(operation.getSqlText());
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.resolve(d).execute(c, table,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				try (var rs = st.executeQuery("SELECT CAST(v6 AS STRING),extract(SECOND FROM v6) FROM "
						+ d.getObjectFullName(table.getCatalogName(), table.getSchemaName(), table.getName()))) {
					assertTrue(rs.next());
					assertEquals(new java.math.BigDecimal("-0.000001"), rs.getBigDecimal(2));
				}
				table.setPrimaryKey("matching_key", table.getColumns().get("id"));
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, row);
				try (var rs = st.executeQuery("SELECT CAST(v6 AS STRING),extract(SECOND FROM v6) FROM "
						+ d.getObjectFullName(table.getCatalogName(), table.getSchemaName(), table.getName()))) {
					assertTrue(rs.next());
					assertEquals(new java.math.BigDecimal("-0.000001"), rs.getBigDecimal(2));
				}
				Row literal = table.newRow();
				literal.put("id", 2);
				for (int i = 0; i < values.length; i++)
					literal.put("v" + i, values[i]);
				table.getRows().add(literal);
				for (var operation : registry.createSql(literal, State.Added))
					st.execute(operation.getSqlText());
				Row nulls = table.newRow();
				nulls.put("id", 3);
				table.getRows().add(nulls);
				Object[] largest = values.clone();
				largest[2] = new com.sqlapp.data.interval.IntervalValue(Integer.MAX_VALUE, 0, java.time.Duration.ZERO);
				largest[9] = java.time.Duration.ofSeconds(Long.MAX_VALUE / 1_000_000,
						Long.MAX_VALUE % 1_000_000 * 1000);
				Row edge = table.newRow();
				edge.put("id", 4);
				for (int i = 0; i < largest.length; i++)
					edge.put("v" + i, largest[i]);
				table.getRows().add(edge);
				var option = com.sqlapp.jdbc.bulk.BulkUpsertOption.builder().useTransaction(false).keyColumn("id")
						.build();
				assertEquals(4, com.sqlapp.jdbc.bulk.BulkUpsertResolver.resolve(d).execute(c, table, option));
				Table read = readTable(c, d, s, table.getName());
				read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				int count = 0;
				for (Row actual : read.getRows()) {
					for (int i = 0; i < qualifiers.length; i++) {
						Column column = table.getColumns().get("v" + i);
						var handler = (com.sqlapp.data.db.datatype.IntervalTypeHandler) d.getDbDataType(column)
								.getJdbcTypeHandler();
						if (((Number) actual.get("id")).intValue() == 3)
							assertNull(actual.get("v" + i));
						else
							assertEquals(handler.prepareInterval(
									((Number) actual.get("id")).intValue() == 4 ? largest[i] : values[i], column)
									.value(), (Object) actual.get("v" + i), qualifiers[i]);
					}
					count++;
				}
				assertEquals(4, count);
				System.out.println("LIVE_ALL_INTERVAL_QUALIFIERS=PASS");
			}
		});
	}

	private Table readTable(Connection c, Databricks d, Schema s, String name) {
		var reader = d.getCatalogReader().getSchemaReader().getTableReader();
		reader.setCatalogName(s.getCatalogName());
		reader.setSchemaName(s.getName());
		reader.setObjectName(name);
		return reader.getAllFull(c).getFirst();
	}

	private void withSchema(Scenario scenario) throws Exception {
		Properties p = new Properties();
		p.setProperty("httpPath", env("HTTP_PATH"));
		p.setProperty("AuthMech", "3");
		p.setProperty("UID", "token");
		p.setProperty("PWD", env("TOKEN"));
		p.setProperty("LogLevel", "0");
		try (Connection c = DriverManager.getConnection("jdbc:databricks://" + env("HOST") + ":443", p)) {
			var d = (Databricks) DialectResolver.getInstance().getDialect(c);
			Schema s = new Schema("sqlapp_verify_" + UUID.randomUUID().toString().replace("-", ""))
					.setCatalogName(env("CATALOG"));
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			boolean created = false;
			try (var st = c.createStatement()) {
				st.setQueryTimeout(120);
				st.execute("CREATE SCHEMA " + q);
				created = true;
				try {
					scenario.run(c, d, s);
				} finally {
					if (created) {
						st.execute("DROP SCHEMA " + q + " CASCADE");
						System.out.println("LIVE_SCHEMA_CLEANUP=PASS");
					}
				}
			}
		}
	}

	private static String env(String key) {
		String v = System.getenv("SQLAPP_DATABRICKS_" + key);
		if (v == null || v.isBlank())
			throw new IllegalStateException("Missing environment variable " + key);
		return v;
	}

	@FunctionalInterface
	interface Scenario {
		void run(Connection c, Databricks d, Schema s) throws Exception;
	}
}
