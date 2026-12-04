package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksNestedVariantTest {
	private Column column(String type) {
		Column column = new Column("payload");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType(type, null, null, column));
		return column;
	}

	@Test
	void preservesSqlNullVariantNullAndTypedTrees() throws Exception {
		Column column = column("ARRAY<VARIANT>");
		String input = "[null,{\"type\":\"VOID\",\"value\":null},{\"type\":\"STRING\",\"value\":\"null\"},{\"type\":\"ARRAY\",\"value\":[{\"type\":\"DATE\",\"value\":\"2026-12-03\"}]}]";
		String canonical = DatabricksJsonHandler.prepareValue(input, column);
		assertEquals(input, canonical);
		assertEquals(canonical, DatabricksJsonHandler.prepareValue(canonical, column));
		String encoded = "[\"{\\\"type\\\":\\\"DATE\\\",\\\"value\\\":\\\"2026-12-03\\\"}\"]";
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(encoded, column));
		var result = (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.ResultSet.class }, (proxy, method, args) -> {
					if (method.getName().equals("getString"))
						return encoded;
					throw new AssertionError(method.getName());
				});
		assertEquals("[{\"type\":\"DATE\",\"value\":\"2026-12-03\"}]",
				new DatabricksJsonHandler().getObject(result, 1, column));
	}

	@Test
	void combinesVariantsWithOtherExactNativeLeaves() {
		Column column = column("STRUCT<MiXeD:MAP<INTERVAL MONTH,VARIANT>,at:TIME(3),amount:DECIMAL(38,12)>");
		String prepared = DatabricksJsonHandler.prepareValue(
				"{\"MiXeD\":{\"-1\":{\"type\":\"BINARY\",\"value\":\"FF00\"}},\"at\":\"12:00\",\"amount\":12345678901234567890123456.123456789012}",
				column);
		assertTrue(prepared.contains("INTERVAL '-1' MONTH"));
		assertTrue(prepared.contains("ff00"));
		assertTrue(prepared.contains("12:00:00.000000"));
		assertTrue(prepared.contains("12345678901234567890123456.123456789012"));
		String sql = new DatabricksJsonHandler().writeExpression("?", column);
		assertEquals(1, sql.chars().filter(c -> c == '?').count());
		assertTrue(sql.contains("schema_of_variant") || sql.contains("AS VARIANT"));
		assertTrue(DatabricksJsonHandler.jsonSchema(column).contains("MAP<STRING,STRING>"));
		assertThrows(UnsupportedOperationException.class,
				() -> DatabricksTypes.validate(column.getDataTypeName(), new Databricks14_1()));
	}

	@Test
	void rejectsUntaggedValuesAndUnsupportedKeys() {
		Column column = column("ARRAY<VARIANT>");
		for (String bad : new String[] { "[1]", "[{}]", "[[1,2]]", "[{\"type\":\"ARRAY\",\"value\":[null]}]" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(bad, column));
		assertThrows(UnsupportedOperationException.class,
				() -> new DatabricksJsonHandler().writeExpression("?", column("MAP<VARIANT,STRING>")));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("[{\"type\":\"DECIMAL(3,1)\",\"value\":\"1.23\"}]", column));
	}

	@Test
	void validatesNestedValuesBeforeBinding() throws Exception {
		var bound = new java.util.ArrayList<Object>();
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
		Column column = column("ARRAY<VARIANT>");
		assertThrows(IllegalArgumentException.class,
				() -> handler.setObject(statement, 1, "[{\"date\":\"2026-12-03\"}]", column));
		assertTrue(bound.isEmpty());
		handler.setObject(statement, 1, "[null,{\"type\":\"VOID\",\"value\":null}]", column);
		assertEquals("[null,{\"type\":\"VOID\",\"value\":null}]", bound.getFirst());
	}
}
