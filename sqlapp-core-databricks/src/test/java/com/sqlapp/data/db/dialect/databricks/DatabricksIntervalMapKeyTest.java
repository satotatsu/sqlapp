package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksIntervalMapKeyTest {
	private Column column(String type) {
		Column column = new Column("payload");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType(type, null, null, column));
		return column;
	}

	@Test
	void canonicalizesKeysAndRejectsSemanticDuplicatesIncludingNullValues() {
		Column seconds = column("MAP<INTERVAL SECOND,STRING>");
		String prepared = DatabricksJsonHandler.prepareValue("{\"-0.000001\":null,\"1\":\"one\"}", seconds);
		assertTrue(prepared.contains("INTERVAL '-0 00:00:00.000001' DAY TO SECOND"), prepared);
		assertEquals(prepared, DatabricksJsonHandler.prepareValue(prepared, seconds));
		for (String text : new String[] {
				"{\"-0.000001\":null,\"INTERVAL '-0 00:00:00.000001' DAY TO SECOND\":\"duplicate\"}",
				"{\"0\":null,\"-0.0\":null}" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(text, seconds));
		Column years = column("MAP<INTERVAL YEAR,STRING>");
		assertEquals("{\"INTERVAL '+12' MONTH\":null}", DatabricksJsonHandler.prepareValue("{\"1\":null}", years));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"1\":null,\"P1Y\":null}", years));
		assertThrows(ArithmeticException.class, () -> DatabricksJsonHandler.prepareValue("{\"P13M\":null}", years));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"0.000000001\":null}", seconds));
		assertThrows(ArithmeticException.class, () -> DatabricksJsonHandler.prepareValue("{\"2147483648\":null}",
				column("MAP<INTERVAL MONTH,STRING>")));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"P1M\":null}", seconds));
	}

	@Test
	void convertsNestedKeysWithOneParameterAndExactFamilyCasts() {
		Column column = column("ARRAY<STRUCT<MiXeD:MAP<INTERVAL SECOND,MAP<INTERVAL YEAR TO MONTH,TIME(3)>>>>");
		var handler = new DatabricksJsonHandler();
		String sql = handler.writeExpression("?", column);
		assertEquals(1, sql.chars().filter(c -> c == '?').count(), sql);
		assertTrue(sql.contains("MAP<STRING,MAP<STRING,TIME(3)>>"), sql);
		assertTrue(sql.contains("AS INTERVAL DAY TO SECOND"), sql);
		assertTrue(sql.contains("AS INTERVAL MONTH"), sql);
		assertTrue(sql.contains("AS INTERVAL YEAR TO MONTH"), sql);
		assertTrue(handler.readExpression("v", column).contains("AS STRING"));
		assertTrue(DatabricksJsonHandler.requiresMapKeyConversion(column));
		assertFalse(DatabricksJsonHandler.requiresMapKeyConversion(column("ARRAY<INTERVAL SECOND>")));
		var baseline = Databricks.fromServerVersion("10.4", false);
		Column months = column("MAP<INTERVAL MONTH,STRING>");
		assertDoesNotThrow(() -> DatabricksTypes.validate(months.getDataTypeName(), baseline));
		assertTrue(baseline.getSqlValueDefinition(months, "{\"-1\":null}").contains("AS INTERVAL MONTH"));
	}

	@Test
	void rejectsDuplicateKeysBeforeJdbcBindingOrLiteralRendering() throws Exception {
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
		Column column = column("MAP<INTERVAL MONTH,STRING>");
		String duplicate = "{\"12\":null,\"P1Y\":null}";
		var handler = new DatabricksJsonHandler();
		assertThrows(IllegalArgumentException.class, () -> handler.setObject(statement, 1, duplicate, column));
		assertTrue(bound.isEmpty());
		assertThrows(IllegalArgumentException.class,
				() -> Databricks.fromServerVersion("2026.46", true).getSqlValueDefinition(column, duplicate));
		handler.setObject(statement, 1, "{\"-1\":null}", column);
		assertEquals("{\"INTERVAL '-1' MONTH\":null}", bound.getFirst());
		handler.setObject(statement, 1, null, column);
		assertNull(bound.getLast());
	}
}
