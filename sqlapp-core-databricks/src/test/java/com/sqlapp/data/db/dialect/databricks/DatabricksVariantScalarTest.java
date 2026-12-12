package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler;

class DatabricksVariantScalarTest {
	private Column column() {
		Column column = new Column("payload");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType("VARIANT", null, null, column));
		return column;
	}

	@Test
	void retainsTypedValuesAndDistinguishesSqlAndVariantNull() {
		Column column = column();
		assertNull(DatabricksJsonHandler.prepareValue(null, column));
		for (String value : new String[] { "{\"type\":\"VOID\",\"value\":null}",
				"{\"type\":\"STRING\",\"value\":\"null\"}", "{\"type\":\"BIGINT\",\"value\":\"-9223372036854775808\"}",
				"{\"type\":\"TIMESTAMP\",\"value\":\"-1\"}", "{\"type\":\"DATE\",\"value\":\"2026-12-03\"}",
				"{\"type\":\"TIMESTAMP_NTZ\",\"value\":\"2026-12-03T12:34:56.123456\"}",
				"{\"type\":\"BINARY\",\"value\":\"00ff80\"}",
				"{\"type\":\"DECIMAL(38,12)\",\"value\":\"12345678901234567890123456.123456789012\"}",
				"{\"type\":\"DOUBLE\",\"value\":\"-0.0\"}", "{\"type\":\"FLOAT\",\"value\":\"NaN\"}" }) {
			String canonical = DatabricksJsonHandler.prepareValue(value, column);
			assertEquals(canonical, DatabricksJsonHandler.prepareValue(canonical, column));
		}
	}

	@Test
	void rejectsUntypedContainersPrecisionLossAndInvalidEnvelopes() {
		Column column = column();
		for (String bad : new String[] { "null", "{}", "[]", "123", "{\"type\":\"VOID\",\"value\":\"null\"}",
				"{\"type\":\"STRING\",\"value\":null}", "{\"type\":\"BIGINT\",\"value\":1}",
				"{\"type\":\"DATE\",\"value\":\"2026-02-30\"}", "{\"type\":\"BINARY\",\"value\":\"xyz\"}",
				"{\"type\":\"VOID\",\"value\":null,\"extra\":0}",
				"{\"type\":\"VOID\",\"type\":\"VOID\",\"value\":null}" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(bad, column), bad);
		assertThrows(UnsupportedOperationException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"type\":\"ARRAY<DATE>\",\"value\":\"[]\"}", column));
		assertThrows(ArithmeticException.class, () -> DatabricksJsonHandler
				.prepareValue("{\"type\":\"TIMESTAMP_NTZ\",\"value\":\"2026-12-03T00:00:00.123456789\"}", column));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"type\":\"DECIMAL(3,1)\",\"value\":\"1.23\"}", column));
		assertThrows(ArithmeticException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"type\":\"DOUBLE\",\"value\":\"1e999\"}", column));
	}

	@Test
	void generatesSingleBindSqlAndPreservesOlderProfileBoundaries() {
		var handler = new DatabricksJsonHandler();
		Column column = column();
		String sql = handler.writeExpression("?", column);
		assertEquals(1, sql.chars().filter(c -> c == '?').count());
		assertTrue(sql.contains("DECIMAL(38,38)"));
		assertTrue(sql.contains("timestamp_micros"));
		assertTrue(handler.readExpression("v", column).contains("raise_error"));
		Table table = new Table("t");
		table.getColumns().add(column);
		assertThrows(UnsupportedOperationException.class, () -> Databricks.fromServerVersion("15.2", false)
				.createSqlFactoryRegistry().createSql(table, com.sqlapp.data.db.sql.SqlType.INSERT));
		assertTrue(DatabricksJsonHandler.requiresJsonConversion(column));
		assertTrue(DatabricksJsonHandler.jsonSchema(column).contains("value:STRING"));
	}

	@Test
	void validatesJdbcValuesBeforeBinding() throws Exception {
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
		Column column = column();
		assertThrows(IllegalArgumentException.class,
				() -> handler.setObject(statement, 1, "{\"date\":\"2026-12-03\"}", column));
		assertTrue(bound.isEmpty());
		handler.setObject(statement, 1, "{\"type\":\"VOID\",\"value\":null}", column);
		assertNotNull(bound.getFirst());
		handler.setObject(statement, 1, null, column);
		assertNull(bound.getLast());
	}
}
