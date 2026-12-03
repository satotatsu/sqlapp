package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksNestedIntervalTest {
	private Column column(String type) {
		Column column = new Column("payload");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType(type, null, null, column));
		return column;
	}

	@Test
	void preservesAllQualifiersAndCanonicalLiterals() {
		for (String qualifier : new String[] { "YEAR", "MONTH", "YEAR TO MONTH", "DAY", "HOUR", "MINUTE", "SECOND",
				"DAY TO HOUR", "DAY TO MINUTE", "DAY TO SECOND", "HOUR TO MINUTE", "HOUR TO SECOND",
				"MINUTE TO SECOND" }) {
			Column column = column("ARRAY<INTERVAL " + qualifier + ">");
			var type = DatabricksIntervalHandler.type("INTERVAL " + qualifier);
			Object value = qualifier.contains("YEAR") || qualifier.equals("MONTH") ? java.time.Period.ofYears(-1)
					: java.time.Duration.ofDays(-1);
			String payload = new com.sqlapp.data.db.datatype.StandardIntervalCodec(type, 18, 6).convert(value).text();
			String input = "[\"" + payload + "\",null]";
			String result = DatabricksJsonHandler.prepareValue(input, column);
			assertTrue(result.contains("INTERVAL '-"), result);
			assertEquals(result, DatabricksJsonHandler.prepareValue(result, column));
			assertTrue(DatabricksTypes.containsInterval(DatabricksTypes.structure(column.getDataTypeName())));
		}
		for (String bad : new String[] { "ARRAY<INTERVAL YEAR TO DAY>", "ARRAY<INTERVAL SECOND(9)>",
				"ARRAY<INTERVAL DAY;DROP TABLE x>" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksTypes.structure(bad));
	}

	@Test
	void rejectsTruncationOverflowAndWrongShapes() {
		Column seconds = column("ARRAY<INTERVAL SECOND>");
		assertEquals("[\"INTERVAL '-0 00:00:00.000001' DAY TO SECOND\",null]",
				DatabricksJsonHandler.prepareValue("[\"-0.000001\",null]", seconds));
		assertThrows(ArithmeticException.class, () -> DatabricksJsonHandler.prepareValue("[\"0.000000001\"]", seconds));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("[\"9223372036854.775808\"]", seconds));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("[\"2147483648\"]", column("ARRAY<INTERVAL MONTH>")));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("[\"-2147483649\"]", column("ARRAY<INTERVAL MONTH>")));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("[\"-9223372036854.775809\"]", seconds));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("[\"P13M\"]", column("ARRAY<INTERVAL YEAR>")));
		for (String bad : new String[] { "[1]", "{}", "[\"INTERVAL '1' MONTH\"]", "[] []" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(bad, seconds));
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue("{\"a\":null,\"a\":null}",
				column("MAP<STRING,INTERVAL DAY>")));
		assertThrows(UnsupportedOperationException.class,
				() -> new DatabricksJsonHandler().readExpression("v", column("MAP<INTERVAL DAY,STRING>")));
	}

	@Test
	void combinesTemporalLeavesWithoutChangingOrdinaryNumbers() {
		Column column = column("STRUCT<MiXeD:MAP<TIME(3),ARRAY<INTERVAL SECOND>>,amount:DECIMAL(38,12)>");
		String result = DatabricksJsonHandler.prepareValue(
				"{\"MiXeD\":{\"12:00\":[\"-0.000001\",null]},\"amount\":12345678901234567890123456.123456789012}",
				column);
		assertTrue(result.contains("12:00:00.000000"), result);
		assertTrue(result.contains("INTERVAL '-0 00:00:00.000001' DAY TO SECOND"), result);
		assertTrue(result.contains("12345678901234567890123456.123456789012"), result);
		assertEquals(result, DatabricksJsonHandler.prepareValue(result, column));
	}

	@Test
	void validatesJdbcAndLiteralValuesBeforeExecution() throws Exception {
		Column column = column("ARRAY<INTERVAL SECOND>");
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
		handler.setObject(statement, 1, "[\"-0.000001\"]", column);
		assertEquals("[\"INTERVAL '-0 00:00:00.000001' DAY TO SECOND\"]", bound.getFirst());
		assertThrows(ArithmeticException.class, () -> handler.setObject(statement, 1, "[\"0.000000001\"]", column));
		assertEquals(1, bound.size());
		assertThrows(ArithmeticException.class,
				() -> Databricks.fromServerVersion("2026.46", true).getSqlValueDefinition(column, "[\"0.000000001\"]"));
		handler.setObject(statement, 1, null, column);
		assertNull(bound.getLast());
	}
}
