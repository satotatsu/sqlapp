package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class DatabricksUniqueTest {
	@Test
	void resolvesUniqueCapabilityWithoutChangingOlderProfiles() throws Exception {
		for (String version : new String[] { "14.1", "18.0", "18.1" })
			assertFalse(Databricks.fromServerVersion(version, false).supportsUniqueConstraints());
		assertFalse(Databricks.fromServerVersion("2026.45", true).supportsUniqueConstraints());
		assertTrue(Databricks.fromServerVersion("18.2.x", false).supportsUniqueConstraints());
		assertTrue(Databricks.fromServerVersion("19.0", false).supportsUniqueConstraints());
		var dialect = Databricks.fromServerVersion("2026.46", true);
		Schema schema = new Schema("s").setDialect(dialect);
		dialect.applyProductInfo(schema);
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		assertTrue(((Databricks) restored.getDialect()).supportsUniqueConstraints());
	}

	@Test
	void generatesInformationalCompositeUniqueAndRejectsOlderOrEnforcedModels() {
		Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.INT));
		table.getColumns().add(new Column("b").setDataType(DataType.INT));
		var unique = table.getConstraints().addUniqueConstraint("uq", table.getColumns());
		var registry = new Databricks18_2().createSqlFactoryRegistry();
		String sql = registry.createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.replaceAll("\\s+", "").contains("UNIQUE(`a`,`b`)NOTENFORCED"), sql);
		assertFalse(table.getColumns().getFirst().isNotNull());
		assertThrows(UnsupportedOperationException.class,
				() -> new Databricks14_1().createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
		unique.setEnforced(true);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
	}
}
