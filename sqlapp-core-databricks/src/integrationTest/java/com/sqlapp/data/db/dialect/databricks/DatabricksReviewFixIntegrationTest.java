package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler;
import com.sqlapp.jdbc.bulk.*;

class DatabricksReviewFixIntegrationTest {
	@Test
	void rejectsDefaultDecimalLossAcrossJdbcBulkAndLiterals() throws Exception {
		withSchema((c, d, schema) -> {
			Table table = table(d, schema, "default_decimal");
			Column amount = new Column("amount").setDataType(DataType.DECIMAL);
			table.getColumns().add(amount);
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (String input : List.of("1.25", "-1.25", "10000000000")) {
					Row bad = table.newRow();
					bad.put("amount", new BigDecimal(input));
					for (var node : registry.createSqlNodes(table, SqlType.INSERT))
						assertThrows(IllegalArgumentException.class, () -> d.createJdbcHandler(node).execute(c, bad));
					Table bulk = table.clone();
					bulk.getRows().clear();
					Row bulkRow = bulk.newRow();
					bulkRow.put("amount", new BigDecimal(input));
					bulk.getRows().add(bulkRow);
					assertThrows(IllegalArgumentException.class,
							() -> BulkInsertResolver.execute(c, bulk, BulkOption.defaults()));
					assertThrows(IllegalArgumentException.class, () -> registry.createSql(bad, State.Added));
				}
				try (var rs = st.executeQuery("SELECT count(*) FROM " + name(d, table))) {
					assertTrue(rs.next());
					assertEquals(0, rs.getLong(1));
				}
				Row good = table.newRow();
				good.put("amount", new BigDecimal("9999999999.0"));
				for (var node : registry.createSqlNodes(table, SqlType.INSERT))
					d.createJdbcHandler(node).execute(c, good);
				try (var rs = st.executeQuery("SELECT amount FROM " + name(d, table))) {
					assertTrue(rs.next());
					assertEquals(new BigDecimal("9999999999"), rs.getBigDecimal(1));
				}
				System.out.println("LIVE_DEFAULT_DECIMAL_EXACT=PASS");
			}
		});
	}

	@Test
	void preservesRenamedColumnDataAndReadsQuotedNamesCaseInsensitively() throws Exception {
		withSchema((c, d, schema) -> {
			Table before = table(d, schema, "x(y");
			before.getColumns().add(new Column("id").setDataType(DataType.INT));
			before.getColumns().add(new Column("old").setDataType(DataType.INT).setRemarks("before"));
			before.getColumns().add(new Column("MiXeD").setDataType(DataType.INT));
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				st.execute("CREATE TABLE " + name(d, before)
						+ " (id INT,`old` INT COMMENT 'before',`MiXeD` INT) USING DELTA TBLPROPERTIES ('delta.columnMapping.mode'='name')");
				st.execute("INSERT INTO " + name(d, before) + " VALUES (1,7,9)");
				var originalReader = d.getCatalogReader().getSchemaReader().getTableReader();
				originalReader.setCatalogName(schema.getCatalogName());
				originalReader.setSchemaName(schema.getName());
				originalReader.setObjectName(before.getName());
				Table original = originalReader.getAllFull(c).getFirst();
				Table after = original.clone();
				after.getColumns().get("old").setName("new").setRemarks("after").setNotNull(true);
				for (var diff : List.of(original.diff(after), after.diff(original))) {
					var operations = registry.createSql(diff, SqlType.ALTER);
					assertEquals(3, operations.size());
					for (var op : operations) {
						assertFalse(op.getSqlText().contains("DROP COLUMN"));
						assertFalse(op.getSqlText().contains("ADD COLUMN"));
						st.execute(op.getSqlText());
					}
					String column = diff.getTarget(Table.class).getColumns().get(1).getName();
					try (var rs = st.executeQuery("SELECT " + d.quote(column) + " FROM " + name(d, before))) {
						assertTrue(rs.next());
						assertEquals(7, rs.getInt(1));
					}
				}
				var reader = d.getCatalogReader().getSchemaReader().getTableReader();
				reader.setCatalogName(schema.getCatalogName());
				reader.setSchemaName(schema.getName());
				reader.setObjectName(before.getName());
				Table read = reader.getAllFull(c).getFirst();
				assertEquals(3, read.getColumns().size());
				assertEquals("before", read.getColumns().get("old").getRemarks());
				var columns = reader.getColumnReader();
				columns.setCatalogName(schema.getCatalogName());
				columns.setSchemaName(schema.getName());
				columns.setObjectName(before.getName());
				for (String filter : List.of("MiXeD", "mixed", "MIXED")) {
					columns.setColumnName(filter);
					var result = columns.getAll(c);
					assertEquals(1, result.size());
					assertEquals("MiXeD", result.getFirst().getName());
				}
				Schema snapshot = new Schema(schema.getName()).setCatalogName(schema.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(read);
				Schema restored = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				assertEquals(read.getDefinition(), restored.getTables().getFirst().getDefinition());
				System.out.println("LIVE_RENAME_QUOTED_METADATA_CASE=PASS");
			}
		});
	}

	@Test
	void transfersIntegralMapKeysAcrossBatchMergeAndRecreation() throws Exception {
		withSchema((c, d, schema) -> {
			Table table = table(d, schema, "integer_maps");
			table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			table.setPrimaryKey(table.getColumns().getFirst());
			String[] names = { "ints", "tiny", "small", "big", "nested" };
			String[] types = { "MAP<INT,STRING>", "MAP<TINYINT,STRING>", "MAP<SMALLINT,STRING>", "MAP<BIGINT,STRING>",
					"ARRAY<STRUCT<MiXeD:MAP<INT,VARIANT>,times:MAP<SMALLINT,TIME(3)>>>" };
			String[] values = { "{\"-2147483648\":\"min\",\"2147483647\":\"max\",\"001\":null}",
					"{\"-128\":\"min\",\"127\":null}", "{\"-32768\":\"min\",\"32767\":\"max\"}",
					"{\"-9223372036854775808\":\"min\",\"9223372036854775807\":\"max\"}",
					"[{\"MiXeD\":{\"001\":{\"type\":\"DATE\",\"value\":\"2026-12-04\"},\"-2\":null,\"3\":{\"type\":\"VOID\",\"value\":null}},\"times\":{\"0\":\"12:34:56.123\"}}]" };
			for (int i = 0; i < names.length; i++) {
				Column column = new Column(names[i]);
				assertTrue(d.setDbType(types[i], null, null, column));
				table.getColumns().add(column);
			}
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				Row first = table.newRow();
				first.put("id", 1);
				for (int i = 0; i < names.length; i++)
					first.put(names[i], values[i]);
				table.getRows().add(first);
				assertEquals(1, BulkInsertResolver.execute(c, table, BulkOption.defaults()));
				Row literal = table.newRow();
				literal.put("id", 2);
				for (int i = 0; i < names.length; i++)
					literal.put(names[i], values[i]);
				for (var op : registry.createSql(literal, State.Added))
					st.execute(op.getSqlText());
				Table multi = table.clone();
				multi.getRows().clear();
				for (int id : new int[] { 3, 4 }) {
					Row row = multi.newRow();
					row.put("id", id);
					for (int i = 0; i < names.length; i++)
						row.put(names[i], values[i]);
					multi.getRows().add(row);
				}
				for (var node : registry.createSqlNodes(multi, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(c, multi);
				first.put("ints", "{\"001\":\"updated\"}");
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, first);
				List<Map<String, Object>> read = readRows(c, d, schema, table.getName());
				assertEquals(4, read.size());
				JsonMapper json = JsonMapper.builder().build();
				for (var row : read)
					for (int i = 0; i < names.length; i++) {
						String input = names[i].equals("ints") && ((Number) row.get("id")).intValue() == 1
								? "{\"001\":\"updated\"}"
								: values[i];
						assertEquals(
								json.readTree(
										DatabricksJsonHandler.prepareValue(input, table.getColumns().get(names[i]))),
								json.readTree((String) row.get(names[i])));
					}
				var reader = d.getCatalogReader().getSchemaReader().getTableReader();
				reader.setCatalogName(schema.getCatalogName());
				reader.setSchemaName(schema.getName());
				reader.setObjectName(table.getName());
				Schema snapshot = new Schema(schema.getName()).setCatalogName(schema.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(reader.getAllFull(c).getFirst());
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var valuesRead : read) {
					Row row = restored.newRow();
					valuesRead.forEach(row::put);
					restored.getRows().add(row);
				}
				assertEquals(4, BulkInsertResolver.execute(c, restored, BulkOption.defaults()));
				var reread = readRows(c, d, schema, table.getName());
				assertEquals(read.size(), reread.size());
				for (int i = 0; i < read.size(); i++) {
					assertEquals(read.get(i).get("id"), reread.get(i).get("id"));
					for (String column : names)
						assertEquals(json.readTree((String) read.get(i).get(column)),
								json.readTree((String) reread.get(i).get(column)));
				}
				System.out.println("LIVE_INTEGRAL_MAP_KEYS=PASS");
			}
		});
	}

	@Test
	void preservesNestedDecimalsAndRejectsImplicitRounding() throws Exception {
		withSchema((c, d, schema) -> {
			Table table = table(d, schema, "nested_decimals");
			table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			table.setPrimaryKey(table.getColumns().getFirst());
			String[] names = { "arr", "mapping", "record", "defaults", "mixed", "precise" };
			String[] types = { "ARRAY<DECIMAL(3,1)>", "MAP<STRING,DECIMAL(3,1)>", "STRUCT<amount:DECIMAL(3,1)>",
					"ARRAY<DECIMAL>", "MAP<INT,STRUCT<amount:DECIMAL(3,1),time:TIME(3)>>", "ARRAY<DECIMAL(38,12)>" };
			String[] good = { "[99.9,-99.9,null,1.20]", "{\"one\":1.20,\"two\":null}", "{\"amount\":-99.9}",
					"[9999999999,null]", "{\"01\":{\"amount\":1.20,\"time\":\"12:34:56.123\"}}",
					"[99999999999999999999999999.123456789012,-0.000000000001]" };
			String[] bad = { "[1.25]", "{\"one\":1.25}", "{\"amount\":1.25}", "[1.25]",
					"{\"01\":{\"amount\":1.25,\"time\":\"12:34:56.123\"}}", "[0.0000000000001]" };
			for (int i = 0; i < names.length; i++) {
				Column column = new Column(names[i]);
				assertTrue(d.setDbType(types[i], null, null, column));
				table.getColumns().add(column);
			}
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (int field = 0; field < names.length; field++) {
					Row invalid = table.newRow();
					invalid.put("id", 0);
					for (int i = 0; i < names.length; i++)
						invalid.put(names[i], i == field ? bad[i] : good[i]);
					for (var node : registry.createSqlNodes(table, SqlType.INSERT))
						assertThrows(IllegalArgumentException.class,
								() -> d.createJdbcHandler(node).execute(c, invalid));
					Table batch = table.clone();
					batch.getRows().clear();
					Row row = batch.newRow();
					for (Column column : table.getColumns())
						row.put(column.getName(), invalid.get(column));
					batch.getRows().add(row);
					assertThrows(IllegalArgumentException.class,
							() -> BulkInsertResolver.execute(c, batch, BulkOption.defaults()));
					assertThrows(IllegalArgumentException.class, () -> registry.createSql(invalid, State.Added));
				}
				try (var rs = st.executeQuery("SELECT count(*) FROM " + name(d, table))) {
					assertTrue(rs.next());
					assertEquals(0, rs.getLong(1));
				}
				for (int id = 1; id <= 4; id++) {
					Row row = table.newRow();
					row.put("id", id);
					for (int i = 0; i < names.length; i++)
						row.put(names[i], good[i]);
					if (id == 1)
						for (var node : registry.createSqlNodes(table, SqlType.INSERT))
							d.createJdbcHandler(node).execute(c, row);
					if (id == 2) {
						Table batch = table.clone();
						batch.getRows().clear();
						Row copy = batch.newRow();
						for (Column column : table.getColumns())
							copy.put(column.getName(), row.get(column));
						batch.getRows().add(copy);
						assertEquals(1, BulkInsertResolver.execute(c, batch, BulkOption.defaults()));
					}
					if (id == 3)
						for (var op : registry.createSql(row, State.Added))
							st.execute(op.getSqlText());
					if (id == 4) {
						table.getRows().add(row);
						for (var node : registry.createSqlNodes(table, SqlType.INSERT_ROWS))
							d.createJdbcHandler(node).execute(c, table);
					}
				}
				Row update = table.newRow();
				update.put("id", 1);
				for (int i = 0; i < names.length; i++)
					update.put(names[i], good[i]);
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, update);
				var read = readRows(c, d, schema, table.getName());
				assertEquals(4, read.size());
				JsonMapper json = JsonMapper.builder()
						.enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
				for (var row : read)
					for (int i = 0; i < names.length; i++)
						assertExactJson(json,
								DatabricksJsonHandler.prepareValue(good[i], table.getColumns().get(names[i])),
								(String) row.get(names[i]));
				var reader = d.getCatalogReader().getSchemaReader().getTableReader();
				reader.setCatalogName(schema.getCatalogName());
				reader.setSchemaName(schema.getName());
				reader.setObjectName(table.getName());
				Schema snapshot = new Schema(schema.getName()).setCatalogName(schema.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(reader.getAllFull(c).getFirst());
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var values : read) {
					Row row = restored.newRow();
					values.forEach(row::put);
					restored.getRows().add(row);
				}
				assertEquals(4, BulkInsertResolver.execute(c, restored, BulkOption.defaults()));
				var reread = readRows(c, d, schema, table.getName());
				assertEquals(4, reread.size());
				for (int i = 0; i < read.size(); i++)
					for (String column : names)
						assertEquals(json.readTree((String) read.get(i).get(column)),
								json.readTree((String) reread.get(i).get(column)));
				System.out.println("LIVE_NESTED_DECIMAL_EXACT=PASS");
			}
		});
	}

	@Test
	void rejectsUnknownStructFieldsWithoutLosingValidNestedData() throws Exception {
		withSchema((c, d, schema) -> {
			Table table = table(d, schema, "json_fields");
			table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			table.setPrimaryKey(table.getColumns().getFirst());
			String[] names = { "record", "arr", "mapping", "converted", "dynamic" };
			String[] types = { "STRUCT<amount:INT,optional:STRING>", "ARRAY<STRUCT<amount:INT>>",
					"MAP<STRING,STRUCT<amount:INT>>", "MAP<INT,STRUCT<amount:INT,at:TIME(3)>>",
					"STRUCT<payload:VARIANT>" };
			String[] good = { "{\"amount\":7}", "[{\"amount\":7},null,{}]",
					"{\"extra\":{\"amount\":7},\"Amount\":null}", "{\"01\":{\"amount\":7,\"at\":\"12:34:56.123\"}}",
					"{\"payload\":{\"type\":\"OBJECT\",\"value\":{\"extra\":{\"type\":\"BIGINT\",\"value\":\"7\"}}}}" };
			String[] bad = { "{\"Amount\":7}", "[{\"Amount\":7}]", "{\"one\":{\"amount\":7,\"extra\":0}}",
					"{\"01\":{\"amount\":7,\"At\":\"12:34:56.123\"}}", "{\"payload\":null,\"extra\":7}" };
			for (int i = 0; i < names.length; i++) {
				Column column = new Column(names[i]);
				assertTrue(d.setDbType(types[i], null, null, column));
				table.getColumns().add(column);
			}
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (int field = 0; field < names.length; field++) {
					Row invalid = table.newRow();
					invalid.put("id", 0);
					for (int i = 0; i < names.length; i++)
						invalid.put(names[i], i == field ? bad[i] : good[i]);
					for (var node : registry.createSqlNodes(table, SqlType.INSERT))
						assertThrows(IllegalArgumentException.class,
								() -> d.createJdbcHandler(node).execute(c, invalid));
					Table batch = table.clone();
					batch.getRows().clear();
					Row row = batch.newRow();
					for (Column column : table.getColumns())
						row.put(column.getName(), invalid.get(column));
					batch.getRows().add(row);
					assertThrows(IllegalArgumentException.class,
							() -> BulkInsertResolver.execute(c, batch, BulkOption.defaults()));
					assertThrows(IllegalArgumentException.class, () -> registry.createSql(invalid, State.Added));
				}
				try (var rs = st.executeQuery("SELECT count(*) FROM " + name(d, table))) {
					assertTrue(rs.next());
					assertEquals(0, rs.getLong(1));
				}
				for (int id = 1; id <= 4; id++) {
					Row row = table.newRow();
					row.put("id", id);
					for (int i = 0; i < names.length; i++)
						row.put(names[i], good[i]);
					if (id == 1)
						for (var node : registry.createSqlNodes(table, SqlType.INSERT))
							d.createJdbcHandler(node).execute(c, row);
					if (id == 2) {
						Table batch = table.clone();
						batch.getRows().clear();
						Row copy = batch.newRow();
						for (Column column : table.getColumns())
							copy.put(column.getName(), row.get(column));
						batch.getRows().add(copy);
						assertEquals(1, BulkInsertResolver.execute(c, batch, BulkOption.defaults()));
					}
					if (id == 3)
						for (var op : registry.createSql(row, State.Added))
							st.execute(op.getSqlText());
					if (id == 4) {
						table.getRows().add(row);
						for (var node : registry.createSqlNodes(table, SqlType.INSERT_ROWS))
							d.createJdbcHandler(node).execute(c, table);
					}
				}
				Row update = table.newRow();
				update.put("id", 1);
				for (int i = 0; i < names.length; i++)
					update.put(names[i], good[i]);
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, update);
				var read = readRows(c, d, schema, table.getName());
				assertEquals(4, read.size());
				JsonMapper json = JsonMapper.builder()
						.enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
				String[] expected = good.clone();
				expected[0] = "{\"amount\":7,\"optional\":null}";
				expected[1] = "[{\"amount\":7},null,{\"amount\":null}]";
				for (var row : read)
					for (int i = 0; i < names.length; i++)
						assertExactJson(json,
								DatabricksJsonHandler.prepareValue(expected[i], table.getColumns().get(names[i])),
								(String) row.get(names[i]));
				var reader = d.getCatalogReader().getSchemaReader().getTableReader();
				reader.setCatalogName(schema.getCatalogName());
				reader.setSchemaName(schema.getName());
				reader.setObjectName(table.getName());
				Schema snapshot = new Schema(schema.getName()).setCatalogName(schema.getCatalogName()).setDialect(d);
				d.applyProductInfo(snapshot);
				snapshot.getTables().add(reader.getAllFull(c).getFirst());
				Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(snapshot.asXml()));
				Table restored = restoredSchema.getTables().getFirst();
				for (var op : registry.createSql(restored, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(restored, SqlType.CREATE))
					st.execute(op.getSqlText());
				for (var values : read) {
					Row row = restored.newRow();
					values.forEach(row::put);
					restored.getRows().add(row);
				}
				assertEquals(4, BulkInsertResolver.execute(c, restored, BulkOption.defaults()));
				var reread = readRows(c, d, schema, table.getName());
				assertEquals(4, reread.size());
				for (int i = 0; i < read.size(); i++)
					for (String column : names)
						assertEquals(json.readTree((String) read.get(i).get(column)),
								json.readTree((String) reread.get(i).get(column)));
				System.out.println("LIVE_JSON_FIELDS_EXACT=PASS");
			}
		});
	}

	@Test
	void executesDollarQuotedFunctionsAndCompoundScriptsThroughSplitter() throws Exception {
		withSchema((c, d, schema) -> {
			assertEquals(d, DialectResolver.getInstance().getDialect(c));
			Schema identity = new Schema("identity").setDialect(d);
			d.applyProductInfo(identity);
			Schema restored = SchemaUtils.readXml(new java.io.StringReader(identity.asXml()));
			assertEquals(d, restored.getDialect());
			Table table = table(d, schema, "script_rows");
			table.getColumns().add(new Column("id").setDataType(DataType.INT));
			String target = name(d, table);
			String function = d.getObjectFullName(schema.getCatalogName(), schema.getName(), "python_increment");
			String script = "BEGIN DECLARE x INT DEFAULT 0; WHILE x < 2 DO INSERT INTO " + target
					+ " VALUES (x); SET x = x + 1; END WHILE; END; "
					+ "BEGIN DECLARE v INT DEFAULT 2; inner_block: BEGIN IF v = 2 THEN INSERT INTO " + target
					+ " VALUES (CASE WHEN v = 2 THEN 2 ELSE 3 END); END IF; END inner_block; END;";
			try (var st = c.createStatement()) {
				st.setQueryTimeout(180);
				for (var op : d.createSqlFactoryRegistry().createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				var blocks = d.createSqlSplitter().parse(script);
				assertEquals(2, blocks.size());
				for (var block : blocks)
					st.execute(block.getText());
				try (var rs = st.executeQuery("SELECT count(*),sum(id) FROM " + target)) {
					assertTrue(rs.next());
					assertEquals(3, rs.getLong(1));
					assertEquals(3, rs.getLong(2));
				}
				String python = "CREATE FUNCTION " + function
						+ "(x INT) RETURNS INT LANGUAGE PYTHON AS $$\n y=x+1; return y\n$$; SELECT " + function
						+ "(4);";
				var statements = d.createSqlSplitter().parse(python);
				assertEquals(2, statements.size());
				st.execute(statements.getFirst().getText());
				try (var rs = st.executeQuery(statements.get(1).getText())) {
					assertTrue(rs.next());
					assertEquals(5, rs.getInt(1));
				}
				System.out.println("LIVE_SPLITTER_COMPOUND_PYTHON_IDENTITY=PASS");
			}
		});
	}

	private void assertExactJson(JsonMapper json, String expected, String actual) {
		// Jackson 3 DecimalNode equality includes scale; native DECIMAL emits its
		// declared scale.
		java.util.Comparator<tools.jackson.databind.JsonNode> numbers = (left,
				right) -> left.isNumber() && right.isNumber() ? left.decimalValue().compareTo(right.decimalValue())
						: left.equals(right) ? 0 : 1;
		assertTrue(json.readTree(expected).equals(numbers, json.readTree(actual)), () -> expected + " != " + actual);
	}

	private List<Map<String, Object>> readRows(Connection c, Databricks d, Schema schema, String name) {
		var reader = d.getCatalogReader().getSchemaReader().getTableReader();
		reader.setCatalogName(schema.getCatalogName());
		reader.setSchemaName(schema.getName());
		reader.setObjectName(name);
		Table table = reader.getAllFull(c).getFirst();
		table.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
		List<Map<String, Object>> rows = new ArrayList<>();
		for (Row row : table.getRows()) {
			Map<String, Object> values = new LinkedHashMap<>();
			for (Column column : table.getColumns())
				values.put(column.getName(), row.get(column));
			rows.add(values);
		}
		rows.sort(Comparator.comparingInt(row -> ((Number) row.get("id")).intValue()));
		return rows;
	}

	private Table table(Databricks d, Schema schema, String name) {
		return new Table(name).setDialect(d).setCatalogName(schema.getCatalogName()).setSchemaName(schema.getName());
	}

	private String name(Databricks d, Table table) {
		return d.getObjectFullName(table.getCatalogName(), table.getSchemaName(), table.getName());
	}

	private String env(String key) {
		String value = System.getenv("SQLAPP_DATABRICKS_" + key);
		if (value == null || value.isBlank())
			throw new IllegalStateException("Missing " + key);
		return value;
	}

	private void withSchema(Scenario scenario) throws Exception {
		Properties p = new Properties();
		p.setProperty("httpPath", env("HTTP_PATH"));
		p.setProperty("AuthMech", "3");
		p.setProperty("UID", "token");
		p.setProperty("PWD", env("TOKEN"));
		p.setProperty("LogLevel", "0");
		try (Connection c = DriverManager.getConnection("jdbc:databricks://" + env("HOST") + ":443", p)) {
			Databricks d = (Databricks) DialectResolver.getInstance().getDialect(c);
			Schema schema = new Schema("sqlapp_verify_" + UUID.randomUUID().toString().replace("-", ""))
					.setCatalogName(env("CATALOG"));
			String q = d.getObjectFullName(schema.getCatalogName(), schema.getName());
			try (var st = c.createStatement()) {
				st.setQueryTimeout(120);
				st.execute("CREATE SCHEMA " + q);
				try {
					scenario.run(c, d, schema);
				} finally {
					st.execute("DROP SCHEMA " + q + " CASCADE");
					System.out.println("LIVE_SCHEMA_CLEANUP=PASS");
				}
			}
		}
	}

	@FunctionalInterface
	private interface Scenario {
		void run(Connection c, Databricks d, Schema schema) throws Exception;
	}
}
