package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksMapKeyRestrictionTest {
	private final Databricks dialect = Databricks.fromServerVersion("2026.46", true);

	private Column column(String type) {
		Column column = new Column("payload");
		assertTrue(dialect.setDbType(type, null, null, column));
		return column;
	}

	@Test
	void retainsMetadataXmlAndDdlForEmptyTables() throws Exception {
		Schema schema = new Schema("s").setDialect(dialect);
		dialect.applyProductInfo(schema);
		int i = 0;
		for (String type : new String[] { "MAP<VARIANT,STRING>", "MAP<GEOMETRY(3857),STRING>",
				"MAP<GEOGRAPHY(4326),STRING>", "MAP<ARRAY<VARIANT>,STRING>", "MAP<STRUCT<g:GEOMETRY(3857)>,STRING>",
				"ARRAY<MAP<VARIANT,STRING>>" }) {
			Table table = new Table("t" + i++);
			table.getColumns().add(column(type));
			schema.getTables().add(table);
		}
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		assertEquals(6, restored.getTables().size());
		for (Table table : restored.getTables())
			assertFalse(dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).isEmpty());
	}

	@Test
	void rejectsDataOperationsBeforeExecutionWithNativeReason() throws Exception {
		var statement = (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[] { java.sql.PreparedStatement.class },
				(proxy, method, args) -> {
					throw new AssertionError("Unexpected JDBC call: " + method.getName());
				});
		for (String type : new String[] { "MAP<VARIANT,STRING>", "MAP<GEOMETRY(3857),STRING>",
				"MAP<GEOGRAPHY(4326),STRING>", "MAP<ARRAY<VARIANT>,STRING>",
				"STRUCT<v:MAP<STRUCT<g:GEOMETRY(3857)>,STRING>>" }) {
			Column column = column(type);
			Table table = new Table("t");
			table.getColumns().add(column);
			var handler = new DatabricksJsonHandler();
			assertTrue(assertThrows(UnsupportedOperationException.class, () -> handler.readExpression("v", column))
					.getMessage().contains("INVALID_MAP_KEY_TYPE"));
			assertThrows(UnsupportedOperationException.class, () -> handler.setObject(statement, 1, null, column));
			assertThrows(UnsupportedOperationException.class, () -> dialect.getSqlValueDefinition(column, "{}"));
			assertThrows(UnsupportedOperationException.class,
					() -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.INSERT));
			assertThrows(UnsupportedOperationException.class,
					() -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.INSERT_ROWS));
		}
	}

	@Test
	void doesNotRejectVariantOrSpatialValuesOrKeywordFieldNames() {
		for (String type : new String[] { "MAP<STRING,VARIANT>", "MAP<TIME(3),GEOMETRY(3857)>",
				"MAP<INTERVAL MONTH,GEOGRAPHY(4326)>" })
			assertDoesNotThrow(() -> new DatabricksJsonHandler().writeExpression("?", column(type)));
		assertFalse(DatabricksTypes.containsVariant(DatabricksTypes.structure("STRUCT<VARIANT:STRING>")));
		assertFalse(DatabricksTypes.containsSpatial(DatabricksTypes.structure("STRUCT<GEOMETRY:STRING>")));
	}
}
