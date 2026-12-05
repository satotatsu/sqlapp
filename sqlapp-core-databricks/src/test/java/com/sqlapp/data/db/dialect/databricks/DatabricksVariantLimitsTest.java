package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksVariantLimitsTest {
	private Column column(String type) {
		Column column = new Column("payload");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType(type, null, null, column));
		return column;
	}

	private String tree(int depth) {
		String value = "{\"type\":\"VOID\",\"value\":null}";
		for (int i = 0; i < depth; i++)
			value = "{\"type\":\"ARRAY\",\"value\":[" + value + "]}";
		return value;
	}

	@Test
	void appliesBudgetsToScalarAndNestedVariantsWithoutSharedState() {
		for (String type : new String[] { "VARIANT", "ARRAY<VARIANT>", "STRUCT<v:VARIANT>" }) {
			Column configured = new DatabricksVariantLimits(40, 2048).applyTo(column(type));
			String input = type.equals("VARIANT") ? tree(33)
					: type.startsWith("ARRAY") ? "[" + tree(33) + "]" : "{\"v\":" + tree(33) + "}";
			assertDoesNotThrow(() -> DatabricksJsonHandler.prepareValue(input, configured));
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(input, column(type)));
			assertEquals(new DatabricksVariantLimits(40, 2048), DatabricksVariantLimits.from(configured.clone()));
			var handler = new DatabricksJsonHandler();
			for (String sql : new String[] { handler.readExpression("v", configured),
					handler.writeExpression("?", configured),
					DatabricksJsonHandler.restoreJsonTypes("v", configured) }) {
				assertTrue(sql.contains("exceeds 40 levels"));
				assertTrue(sql.contains("exceeds 2048 nodes"));
			}
			assertEquals(1, handler.writeExpression("?", configured).chars().filter(c -> c == '?').count());
		}
	}

	@Test
	void enforcesNodeBudgetAndTighterDepth() {
		String wide = "{\"type\":\"ARRAY\",\"value\":[" + String.join(",", java.util.Collections.nCopies(1024, tree(0)))
				+ "]}";
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(wide, column("VARIANT")));
		assertDoesNotThrow(() -> DatabricksJsonHandler.prepareValue(wide,
				new DatabricksVariantLimits(32, 1025).applyTo(column("VARIANT"))));
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(tree(2),
				new DatabricksVariantLimits(1, 1024).applyTo(column("VARIANT"))));
	}

	@Test
	void rejectsInvalidSettingsEvenForNullValues() {
		assertThrows(IllegalArgumentException.class, () -> new DatabricksVariantLimits(0, 1024));
		assertThrows(IllegalArgumentException.class, () -> new DatabricksVariantLimits(65, 1024));
		assertThrows(IllegalArgumentException.class, () -> new DatabricksVariantLimits(32, 16385));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksVariantLimits.DEFAULT.applyTo(column("ARRAY<STRING>")));
		for (String invalid : new String[] { "0", "-1", "65", "abc", " 32", "999999999999" }) {
			Column c = column("VARIANT");
			c.getSpecifics().put(DatabricksVariantLimits.DEPTH_KEY, invalid);
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(null, c));
			assertThrows(IllegalArgumentException.class, () -> new DatabricksJsonHandler().readExpression("v", c));
		}
	}

	@Test
	void retainsOverridesInXmlWithoutChangingDdl() throws Exception {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		var schema = new com.sqlapp.data.schemas.Schema("s").setDialect(dialect);
		dialect.applyProductInfo(schema);
		var table = new com.sqlapp.data.schemas.Table("t");
		table.getColumns().add(column("ARRAY<VARIANT>"));
		schema.getTables().add(table);
		var registry = dialect.createSqlFactoryRegistry();
		String before = registry.createSql(table, com.sqlapp.data.db.sql.SqlType.CREATE).getFirst().getSqlText();
		var original = table.clone();
		new DatabricksVariantLimits(40, 2048).applyTo(table.getColumns().getFirst());
		assertEquals(before, registry.createSql(table, com.sqlapp.data.db.sql.SqlType.CREATE).getFirst().getSqlText());
		assertTrue(registry.createSql(original.diff(table), com.sqlapp.data.db.sql.SqlType.ALTER).isEmpty());
		com.sqlapp.data.schemas.Schema restored = com.sqlapp.data.schemas.SchemaUtils
				.readXml(new java.io.StringReader(schema.asXml()));
		assertEquals(new DatabricksVariantLimits(40, 2048),
				DatabricksVariantLimits.from(restored.getTables().getFirst().getColumns().getFirst()));
	}

	@Test
	void generatedMutationsAndLiteralsUseTheConfiguredBudget() {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		var table = new com.sqlapp.data.schemas.Table("t").setDialect(dialect);
		table.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		table.setPrimaryKey(table.getColumns().getFirst());
		Column payload = new DatabricksVariantLimits(40, 2048).applyTo(column("ARRAY<VARIANT>"));
		table.getColumns().add(payload);
		var row = table.newRow();
		row.put("id", 1);
		row.put("payload", "[" + tree(33) + "]");
		table.getRows().add(row);
		var registry = dialect.createSqlFactoryRegistry();
		for (var type : new com.sqlapp.data.db.sql.SqlType[] { com.sqlapp.data.db.sql.SqlType.INSERT,
				com.sqlapp.data.db.sql.SqlType.MERGE, com.sqlapp.data.db.sql.SqlType.INSERT_ROWS }) {
			String sql = registry.createSql(table, type).getFirst().getSqlText();
			assertTrue(sql.contains("exceeds 40 levels"), sql);
			assertTrue(sql.contains("exceeds 2048 nodes"), sql);
		}
		String literal = dialect.getSqlValueDefinition(payload, row.get("payload"));
		assertTrue(literal.contains("exceeds 40 levels"));
	}
}
