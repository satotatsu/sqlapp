package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksNestedTimeTest {
	private Column column(String type) {
		Column column = new Column("payload");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType(type, null, null, column));
		return column;
	}

	@Test
	void preservesNestedPrecisionNullsCaseAndLargeDecimals() {
		Column column = column(
				"STRUCT<MiXeD:ARRAY<TIME(3)>,byName:MAP<STRING,TIME>,whole:TIME(0),amount:DECIMAL(38,12),missing:TIME(6)>");
		String input = "{\"MiXeD\":[\"12:34:56.123\",null],\"byName\":{\"a\":\"23:59:59.999999\"},\"whole\":\"00:00\",\"amount\":12345678901234567890123456.123456789012,\"missing\":null}";
		String prepared = DatabricksJsonHandler.prepareValue(input, column);
		assertTrue(prepared.contains("\"MiXeD\":[\"12:34:56.123000\",null]"), prepared);
		assertTrue(prepared.contains("\"whole\":\"00:00:00.000000\""), prepared);
		assertTrue(prepared.contains("12345678901234567890123456.123456789012"), prepared);
		assertTrue(prepared.contains("\"missing\":null"), prepared);
		assertEquals(prepared, DatabricksJsonHandler.prepareValue(prepared, column));
		assertTrue(new DatabricksJsonHandler().writeExpression("?", column).contains("'timeFormat','HH:mm:ss.SSSSSS'"));
		assertFalse(DatabricksTypes.containsTime(DatabricksTypes.structure("STRUCT<TIME:STRING>")));
		assertTrue(DatabricksTypes.equivalent("array<TIME(6)>", DatabricksTypes.structure("ARRAY<time>")));
		assertTrue(DatabricksTypes.equivalent("struct<MiXeD:time(3)>",
				DatabricksTypes.structure("STRUCT<MiXeD:TIME( 3 )>")));
		assertFalse(DatabricksTypes.equivalent("struct<mixed:time(3)>",
				DatabricksTypes.structure("STRUCT<MiXeD:TIME(3)>")));
		assertThrows(UnsupportedOperationException.class,
				() -> DatabricksTypes.validate(column.getDataTypeName(), new Databricks14_1()));
		for (String bad : new String[] { "ARRAY<TIME(7)>", "STRUCT<t:TIME(-1)>", "ARRAY<TIME(3);DROP TABLE x>" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksTypes.validate(bad));
	}

	@Test
	void rejectsNestedTruncationInvalidShapesAndAmbiguousJson() {
		Column array = column("ARRAY<TIME(3)>");
		for (String bad : new String[] { "[\"12:34:56.123456\"]", "[\"12:34:56.123456789\"]", "[\"12:00+09:00\"]",
				"[24]", "{}", "[] []" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(bad, array), bad);
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler
				.prepareValue("{\"t\":\"01:00\",\"t\":\"02:00\"}", column("STRUCT<t:TIME>")));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("[\"12:00:00.1\"]", column("ARRAY<TIME(0)>")));
		Column keys = column("MAP<TIME(3),STRING>");
		assertEquals("{\"12:00:00.000000\":null}", DatabricksJsonHandler.prepareValue("{\"12:00\":null}", keys));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"12:00\":null,\"12:00:00\":\"duplicate\"}", keys));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"12:00:00.000001\":null}", keys));
		Column nested = column("ARRAY<STRUCT<MiXeD:MAP<TIME(3),MAP<TIME(0),TIME(6)>>>>");
		String sql = new DatabricksJsonHandler().writeExpression("?", nested);
		assertEquals(1, sql.chars().filter(c -> c == '?').count());
		assertTrue(sql.contains("transform_keys"), sql);
		assertTrue(sql.contains("MAP<STRING,MAP<STRING,TIME(6)>>"), sql);
		assertTrue(sql.contains("IS NULL THEN NULL"), sql);
		assertTrue(new DatabricksJsonHandler().readExpression("v", nested).contains("AS STRING"));
	}

	@Test
	void literalsShareTheValidatorAndExistingJsonTransportIsUnchanged() {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		Column array = column("ARRAY<TIME(3)>");
		assertTrue(dialect.getSqlValueDefinition(array, "[\"12:34:56.123\"]").contains("12:34:56.123000"));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.getSqlValueDefinition(array, "[\"12:34:56.123456\"]"));
		String ordinary = " [ 12345678901234567890123456.123456789012, null ] ";
		assertEquals(ordinary, DatabricksJsonHandler.prepareValue(ordinary, column("ARRAY<DECIMAL(38,12)>")));
	}

	@Test
	void validatesColumnAwareJdbcValuesBeforeBinding() throws Exception {
		java.util.List<Object> bound = new java.util.ArrayList<>();
		var statement = (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[] { java.sql.PreparedStatement.class },
				(proxy, method, args) -> {
					if (method.getName().equals("setString")) {
						bound.add(args[1]);
						return null;
					}
					if (method.getName().equals("setNull")) {
						bound.add(null);
						return null;
					}
					throw new AssertionError(method.getName());
				});
		var handler = new DatabricksJsonHandler();
		Column array = column("ARRAY<TIME(3)>");
		handler.setObject(statement, 1, "[\"12:34:56.123\"]", array);
		assertEquals("[\"12:34:56.123000\"]", bound.getFirst());
		assertThrows(IllegalArgumentException.class,
				() -> handler.setObject(statement, 1, "[\"12:34:56.123456\"]", array));
		assertEquals(1, bound.size());
		handler.setObject(statement, 1, null, array);
		assertNull(bound.getLast());
		assertThrows(IllegalArgumentException.class, () -> handler.setObject(statement, 1,
				"{\"12:00\":null,\"12:00:00\":null}", column("MAP<TIME,STRING>")));
		assertEquals(2, bound.size());
		var resultSet = (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.ResultSet.class }, (proxy, method, args) -> {
					if (method.getName().equals("getString"))
						return "{\"12:00:00\":null}";
					throw new AssertionError(method.getName());
				});
		assertEquals("{\"12:00:00.000000\":null}", handler.getObject(resultSet, 1, column("MAP<TIME,STRING>")));
	}

	@Test
	void insertsConvertMapKeysOutsideTheValuesTableAndPreserveAllBinds() {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		var table = new com.sqlapp.data.schemas.Table("t").setDialect(dialect);
		table.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		table.getColumns().add(column("ARRAY<STRUCT<MiXeD:MAP<TIME(3),TIME(6)>>>"));
		for (int id : new int[] { 1, 2 }) {
			var row = table.newRow();
			row.put("id", id);
			row.put("payload", "[{\"MiXeD\":{\"12:00\":null}}]");
			table.getRows().add(row);
		}
		var registry = dialect.createSqlFactoryRegistry();
		String single = registry.createSqlNodes(table, com.sqlapp.data.db.sql.SqlType.INSERT).getFirst()
				.eval(table.getRows().getFirst()).getSql();
		assertFalse(single.contains("VALUES"), single);
		assertTrue(single.contains("SELECT"), single);
		String multi = registry.createSqlNodes(table, com.sqlapp.data.db.sql.SqlType.INSERT_ROWS).getFirst().eval(table)
				.getSql();
		assertEquals(4, multi.chars().filter(c -> c == '?').count(), multi);
		assertTrue(multi.indexOf("transform_keys") < multi.indexOf("VALUES"), multi);
		assertFalse(multi.substring(multi.indexOf("VALUES")).contains("transform_keys"), multi);
		table.getColumns().remove("payload");
		String ordinary = registry.createSql(table, com.sqlapp.data.db.sql.SqlType.INSERT).getFirst().getSqlText();
		assertEquals(1, ordinary.split("VALUES", -1).length - 1, ordinary);
	}
}
