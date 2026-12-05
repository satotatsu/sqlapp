package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler;

class DatabricksNestedDecimalTest {
	private final Databricks dialect = Databricks.fromServerVersion("2026.46", true);

	private Column column(String type) {
		Column c = new Column("payload");
		assertTrue(dialect.setDbType(type, null, null, c));
		return c;
	}

	@Test
	void rejectsRoundingAndOverflowAtEveryContainerDepth() {
		String[] types = { "ARRAY<DECIMAL(3,1)>", "MAP<STRING,NUMERIC(3,1)>", "STRUCT<amount:DECIMAL(3,1)>",
				"ARRAY<STRUCT<items:MAP<STRING,ARRAY<DECIMAL(3,1)>>>>" };
		String[] documents = { "[%s]", "{\"one\":%s}", "{\"amount\":%s}", "[{\"items\":{\"one\":[%s]}}]" };
		for (int i = 0; i < types.length; i++) {
			Column c = column(types[i]);
			for (String value : List.of("1.25", "-1.25", "100", "-100", "1e3")) {
				String json = documents[i].formatted(value);
				assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(json, c),
						types[i] + json);
			}
			for (String value : List.of("99.9", "-99.9", "1.20", "0", "null")) {
				String json = documents[i].formatted(value);
				assertEquals(json, DatabricksJsonHandler.prepareValue(json, c));
			}
		}
	}

	@Test
	void honorsNativeDefaultsAndFullPrecisionWithoutReformatting() {
		for (String type : List.of("DECIMAL", "NUMERIC", "DECIMAL(10)", "numeric ( 10 , 0 )")) {
			Column c = column("ARRAY<" + type + ">");
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue("[1.25]", c));
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue("[10000000000]", c));
			assertEquals("[9999999999.0, null]", DatabricksJsonHandler.prepareValue("[9999999999.0, null]", c));
		}
		String json = "[ 99999999999999999999999999.123456789012, -0.000000000001, null ]";
		assertEquals(json, DatabricksJsonHandler.prepareValue(json, column("ARRAY<DECIMAL(38,12)>")));
	}

	@Test
	void validatesDecimalsAlongsideExistingTimeAndMapKeyConversions() {
		Column c = column("MAP<INT,STRUCT<amount:DECIMAL(3,1),time:TIME(3)>>");
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"01\":{\"amount\":1.25,\"time\":\"12:00:00\"}}", c));
		assertEquals("{\"1\":{\"amount\":1.2,\"time\":\"12:00:00.000000\"}}",
				DatabricksJsonHandler.prepareValue("{\"01\":{\"amount\":1.20,\"time\":\"12:00:00\"}}", c));
	}

	@Test
	void rejectsNonNumericJsonAndInvalidDecimalParameters() {
		Column c = column("ARRAY<DECIMAL(3,1)>");
		for (String json : List.of("[\"1.2\"]", "[true]", "[{}]", "[[]]", "[1.2] trailing"))
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(json, c));
		for (String type : List.of("DECIMAL(0)", "DECIMAL(39,0)", "DECIMAL(3,4)", "DECIMAL(999999999999999999999999)"))
			assertThrows(IllegalArgumentException.class,
					() -> DatabricksJsonHandler.prepareValue(null, column("ARRAY<" + type + ">")));
		assertNull(DatabricksJsonHandler.prepareValue(null, c));
	}

	@Test
	void bindingAndLiteralsRejectBeforeExecutionAndKeepNativeSqlShape() throws Exception {
		Column c = column("ARRAY<DECIMAL(3,1)>");
		var statement = (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[] { java.sql.PreparedStatement.class },
				(proxy, method, args) -> {
					throw new AssertionError("Unexpected binding");
				});
		var handler = new DatabricksJsonHandler();
		assertThrows(IllegalArgumentException.class, () -> handler.setObject(statement, 1, "[1.25]", c));
		assertThrows(IllegalArgumentException.class, () -> dialect.getSqlValueDefinition(c, "[1.25]"));
		String sql = handler.writeExpression("?", c);
		assertTrue(sql.startsWith("from_json(?, 'ARRAY<DECIMAL(3,1)>'"), sql);
		assertEquals(1, sql.chars().filter(ch -> ch == '?').count());
		assertFalse(DatabricksJsonHandler.requiresJsonConversion(c));
	}

	@Test
	void largeDocumentValidationDoesNotLeakProfilesOrSkipLateValues() {
		Column first = column("ARRAY<DECIMAL(3,1)>");
		String prefix = "[" + "1.2,".repeat(1000);
		String valid = prefix + "null]";
		assertEquals(valid, DatabricksJsonHandler.prepareValue(valid, first));
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(prefix + "1.25]", first));
		Column second = column("ARRAY<DECIMAL(3,2)>");
		assertEquals("[1.25]", DatabricksJsonHandler.prepareValue("[1.25]", second));
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue("[1.25]", first));
	}

	@Test
	void rejectsHugeExponentsWithoutAmplifyingTheirRepresentation() {
		Column scalar = new Column("amount").setDataType(com.sqlapp.data.db.datatype.DataType.DECIMAL).setLength(38)
				.setScale(12);
		for (String value : List.of("1E+100000000", "-1E+100000000", "1E-100000000")) {
			assertThrows(IllegalArgumentException.class,
					() -> com.sqlapp.data.db.dialect.databricks.util.DatabricksDecimalHandler
							.exact(new java.math.BigDecimal(value), scalar));
			assertThrows(IllegalArgumentException.class,
					() -> DatabricksJsonHandler.prepareValue("[" + value + "]", column("ARRAY<DECIMAL(38,12)>")));
		}
		assertEquals(new java.math.BigDecimal("0.000000000000"),
				com.sqlapp.data.db.dialect.databricks.util.DatabricksDecimalHandler
						.exact(new java.math.BigDecimal("0E+100000000"), scalar));
	}

}
