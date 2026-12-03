package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksVariantTest {
	@Test
	void variantSchemaUsesConservativeVersionBoundariesAndXmlIdentity() throws Exception {
		assertFalse(Databricks.fromServerVersion("15.2", false).supportsVariantMetadata());
		assertTrue(Databricks.fromServerVersion("15.3", false).supportsVariantMetadata());
		assertFalse(Databricks.fromServerVersion("2026.45", true).supportsVariantMetadata());
		var dialect = Databricks.fromServerVersion("2026.46", true);
		Schema schema = new Schema("s").setDialect(dialect);
		dialect.applyProductInfo(schema);
		Table table = new Table("variants");
		schema.getTables().add(table);
		Column column = new Column("payload");
		assertTrue(dialect.setDbType("VARIANT", null, null, column));
		table.getColumns().add(column);
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		assertEquals(DataType.OTHER, restored.getTables().getFirst().getColumns().getFirst().getDataType());
		String sql = restored.getDialect().createSqlFactoryRegistry().createSql(restored, SqlType.CREATE).getLast()
				.getSqlText();
		assertTrue(sql.contains("VARIANT"), sql);
		assertThrows(UnsupportedOperationException.class, () -> Databricks.fromServerVersion("15.2", false)
				.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}

	@Test
	void nestedVariantsArePreservedInTypesAndRejectedByLossyJsonTransport() {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		for (String type : new String[] { "VARIANT", "ARRAY<VARIANT>", "STRUCT<MiXeD:MAP<STRING,VARIANT>>" }) {
			Column column = new Column("v");
			assertTrue(dialect.setDbType(type, null, null, column));
			assertTrue(DatabricksTypes.containsVariant(DatabricksTypes.structure(type)));
			Table table = new Table("nested_variants");
			table.getColumns().add(column);
			assertTrue(dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText()
					.contains(type));
			var handler = dialect.getDbDataType(column).getJdbcTypeHandler();
			assertThrows(UnsupportedOperationException.class, () -> handler.readExpression("v", column));
			assertThrows(UnsupportedOperationException.class, () -> handler.writeExpression("?", column));
			assertThrows(UnsupportedOperationException.class, () -> dialect.getSqlValueDefinition(column, "null"));
			assertThrows(UnsupportedOperationException.class,
					() -> DatabricksTypes.validate(type, new Databricks14_1()));
		}
		assertFalse(DatabricksTypes.containsVariant(DatabricksTypes.structure("STRUCT<VARIANT:STRING>")));
		assertThrows(IllegalArgumentException.class, () -> DatabricksTypes.validate("VARIANT; DROP TABLE t"));
	}
}
