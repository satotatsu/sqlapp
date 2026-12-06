package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler;

class DatabricksJsonFieldsTest {
	private final Databricks dialect = Databricks.fromServerVersion("2026.46", true);

	private Column column(String type) {
		Column c = new Column("payload");
		assertTrue(dialect.setDbType(type, null, null, c));
		return c;
	}

	@Test
	void rejectsUnknownAndWrongCaseStructFieldsAtEveryDepth() {
		String[] types = { "STRUCT<amount:INT>", "STRUCT<amount:DECIMAL(3,1)>", "ARRAY<STRUCT<amount:INT>>",
				"MAP<STRING,STRUCT<amount:INT>>", "ARRAY<MAP<INT,STRUCT<amount:INT,at:TIME>>>" };
		String[] wrong = { "{\"Amount\":7}", "{\"amount\":1.2,\"extra\":7}", "[{\"Amount\":7}]",
				"{\"one\":{\"Amount\":7}}", "[{\"1\":{\"amount\":7,\"at\":\"12:00\",\"extra\":0}}]" };
		for (int i = 0; i < types.length; i++) {
			Column c = column(types[i]);
			String json = wrong[i];
			var error = assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(json, c));
			assertTrue(error.getMessage().contains("STRUCT field"), error.getMessage());
		}
	}

	@Test
	void preservesValidFieldsOmissionsNullsAndOrdinaryJsonFormatting() {
		Column c = column("STRUCT<`MiXeD`:INT,`odd.name`:ARRAY<STRUCT<label:STRING>>>");
		for (String json : List.of("{}", "{ \"MiXeD\": 7, \"odd.name\": [ { \"label\": \"ok\" }, null, {} ] }",
				"{\"MiXeD\":null}", "null"))
			assertEquals(json, DatabricksJsonHandler.prepareValue(json, c));
		assertNull(DatabricksJsonHandler.prepareValue(null, c));
	}

	@Test
	void validatesPlainContainerShapesAndRejectsDuplicateFields() {
		for (String input : List.of("{\"amount\":1,\"amount\":2}", "{\"amount\":1} {}", "[]"))
			assertThrows(IllegalArgumentException.class,
					() -> DatabricksJsonHandler.prepareValue(input, column("STRUCT<amount:INT>")));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("{}", column("ARRAY<INT>")));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("[]", column("MAP<STRING,INT>")));
	}

	@Test
	void keepsDynamicMapKeysAndTypedVariantObjectMembers() {
		String map = "{\"Amount\":7,\"extra\":null}";
		assertEquals(map, DatabricksJsonHandler.prepareValue(map, column("MAP<STRING,INT>")));
		Column c = column("STRUCT<payload:VARIANT>");
		String json = "{\"payload\":{\"type\":\"OBJECT\",\"value\":{\"extra\":{\"type\":\"BIGINT\",\"value\":\"7\"}}}}";
		assertNotNull(DatabricksJsonHandler.prepareValue(json, c));
	}

	@Test
	void rejectsBeforeJdbcBindingAndLiteralRendering() throws Exception {
		Column c = column("STRUCT<amount:INT>");
		var statement = (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[] { java.sql.PreparedStatement.class },
				(proxy, method, args) -> {
					throw new AssertionError("Unexpected binding");
				});
		assertThrows(IllegalArgumentException.class,
				() -> new DatabricksJsonHandler().setObject(statement, 1, "{\"Amount\":7}", c));
		assertThrows(IllegalArgumentException.class, () -> dialect.getSqlValueDefinition(c, "{\"Amount\":7}"));
	}
}
