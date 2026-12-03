package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler;

class DatabricksVariantTreeTest {
	private Column column() {
		Column column = new Column("v");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType("VARIANT", null, null, column));
		return column;
	}

	@Test
	void preservesHeterogeneousTypedTreesAndCanonicalizesObjectOrder() {
		String input = "{\"type\":\"OBJECT\",\"value\":{\"z\":{\"type\":\"ARRAY\",\"value\":[{\"type\":\"DATE\",\"value\":\"2026-12-03\"},{\"type\":\"VOID\",\"value\":null},{\"type\":\"BINARY\",\"value\":\"FF00\"}]},\"a\":{\"type\":\"OBJECT\",\"value\":{}}}}";
		String result = DatabricksJsonHandler.prepareValue(input, column());
		assertTrue(result.indexOf("\"a\"") < result.indexOf("\"z\""), result);
		assertTrue(result.contains("ff00"));
		assertTrue(result.contains("DATE"));
		assertEquals(result, DatabricksJsonHandler.prepareValue(result, column()));
		assertEquals("{\"type\":\"ARRAY\",\"value\":[]}",
				DatabricksJsonHandler.prepareValue("{\"type\":\"ARRAY\",\"value\":[]}", column()));
	}

	@Test
	void rejectsMissingTagsDuplicateFieldsAndLossyLeaves() {
		for (String bad : new String[] { "{\"type\":\"ARRAY\",\"value\":[null]}",
				"{\"type\":\"ARRAY\",\"value\":\"[]\"}", "{\"type\":\"OBJECT\",\"value\":[]}",
				"{\"type\":\"OBJECT\",\"value\":{\"a\":{\"type\":\"VOID\",\"value\":null},\"a\":{\"type\":\"VOID\",\"value\":null}}}" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(bad, column()));
		assertThrows(ArithmeticException.class, () -> DatabricksJsonHandler.prepareValue(
				"{\"type\":\"ARRAY\",\"value\":[{\"type\":\"DECIMAL(3,1)\",\"value\":\"1.23\"}]}", column()));
	}

	@Test
	void boundsDepthAndSizeWithoutTruncation() {
		String node = "{\"type\":\"VOID\",\"value\":null}";
		String deep = node;
		for (int i = 0; i < 32; i++)
			deep = "{\"type\":\"ARRAY\",\"value\":[" + deep + "]}";
		assertDoesNotThrow(() -> DatabricksJsonHandler.prepareValue(wrapDepth(32), column()));
		String tooDeep = "{\"type\":\"ARRAY\",\"value\":[" + deep + "]}";
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(tooDeep, column()));
		String tooWide = "{\"type\":\"ARRAY\",\"value\":[" + String.join(",", java.util.Collections.nCopies(1024, node))
				+ "]}";
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(tooWide, column()));
	}

	private String wrapDepth(int depth) {
		String node = "{\"type\":\"VOID\",\"value\":null}";
		for (int i = 0; i < depth; i++)
			node = "{\"type\":\"ARRAY\",\"value\":[" + node + "]}";
		return node;
	}

	@Test
	void capturesParametersOnceAndUsesPublicVariantPrimitives() {
		var handler = new DatabricksJsonHandler();
		String sql = handler.writeExpression("?", column());
		assertEquals(1, sql.chars().filter(c -> c == '?').count(), sql);
		assertTrue(sql.contains("MAP<STRING,VARIANT>"));
		assertTrue(sql.contains("map_concat"));
		assertFalse(sql.contains("variant_set("));
		assertTrue(handler.readExpression("v", column()).contains("exceeds 32 levels"));
	}
}
