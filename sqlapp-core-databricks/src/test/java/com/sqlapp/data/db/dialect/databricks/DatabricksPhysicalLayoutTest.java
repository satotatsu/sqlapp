package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser;

class DatabricksPhysicalLayoutTest {
	private Table table() {
		Table table = new Table("events");
		table.getColumns().add(new Column("Id").setDataType(DataType.INT));
		table.getColumns().add(new Column("Event Time").setDataType(DataType.TIMESTAMP));
		return table;
	}

	private String create(Databricks dialect, Table table) {
		return dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
	}

	@Test
	void explicitClusteringUsesQuotedResolvedColumnsAndVersionBoundary() {
		Table table = table().setClustering(Clustering.byColumns("Event Time", "Id"));
		String sql = create(DialectHolder.databricks13_3, table);
		assertTrue(sql.replaceAll("\\s+", "").contains("CLUSTERBY(`EventTime`,`Id`)"), sql);
		assertTrue(sql.contains("`Event Time`"), sql);
		assertThrows(UnsupportedOperationException.class, () -> create(DialectHolder.databricks11_3, table));
		table.setClustering(Clustering.byColumns("missing"));
		assertThrows(IllegalArgumentException.class, () -> create(DialectHolder.databricks13_3, table));
		table.setClustering(Clustering.byColumns("Id").setClusteringMethod(ClusteringMethod.SORTED));
		assertThrows(UnsupportedOperationException.class, () -> create(DialectHolder.databricks13_3, table));
		table.setClustering(null).setDistribution(Distribution.hash("Id"));
		assertThrows(UnsupportedOperationException.class, () -> create(DialectHolder.databricks13_3, table));
	}

	@Test
	void automaticClusteringRequiresVerified154RuntimeAndIsPreservedInNativeMetadata() {
		Table table = table().setClustering(Clustering.automatic());
		assertThrows(UnsupportedOperationException.class, () -> create(DialectHolder.databricks14_1, table));
		assertFalse(Databricks.fromServerVersion("15.3", false).supportsAutomaticClustering());
		assertTrue(create(Databricks.fromServerVersion("15.4", false), table).contains("CLUSTER BY AUTO"));
		table.setDefinition(
				"CREATE TABLE events (Id INT, `Event Time` TIMESTAMP) USING DELTA CLUSTER BY (`Event Time`, Id) COMMENT 'CLUSTER BY fake'");
		DatabricksDdlParser.enrich(table);
		assertEquals(ClusteringMethod.LIQUID, table.getClustering().getClusteringMethod());
		assertEquals("Event Time", table.getClustering().getColumns().getFirst().getName());
		table.setDefinition("CREATE TABLE events (Id INT) USING DELTA CLUSTER BY AUTO");
		DatabricksDdlParser.enrich(table);
		assertEquals(ClusteringMode.AUTO, table.getClustering().getClusteringMode());
		table.setDefinition(
				"CREATE TABLE events (payload STRUCT<value:INT>) USING DELTA CLUSTER BY (`payload`.`value`)");
		DatabricksDdlParser.enrich(table);
		assertEquals("`payload`.`value`", table.getClustering().getExpression());
		assertTrue(create(DialectHolder.databricks13_3, table).contains("CLUSTER BY (`payload`.`value`)"));
	}

	@Test
	void automaticClusteringUsesVerifiedWarehouseBoundaryAndSurvivesSchemaXml() throws Exception {
		assertFalse(Databricks.fromServerVersion("2026.45", true).supportsAutomaticClustering());
		var dialect = Databricks.fromServerVersion("2026.46", true);
		assertTrue(dialect.supportsAutomaticClustering());
		Schema schema = new Schema("s").setDialect(dialect);
		dialect.applyProductInfo(schema);
		schema.getTables().add(table().setClustering(Clustering.automatic()));
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		assertTrue(create((Databricks) restored.getDialect(), restored.getTables().getFirst())
				.contains("CLUSTER BY AUTO"));
	}

	@Test
	void automaticAlterDoesNotIgnorePhysicalChanges() {
		Table table = table();
		Table changed = table.clone().setClustering(Clustering.byColumns("Id"));
		var operations = DialectHolder.databricks13_3.createSqlFactoryRegistry().createSql(table.diff(changed),
				SqlType.ALTER);
		assertEquals(1, operations.size());
		assertTrue(operations.getFirst().getSqlText().contains("CLUSTER BY (`Id`)"));
		Table distributed = table.clone().setDistribution(Distribution.hash("Id"));
		assertThrows(UnsupportedOperationException.class, () -> DialectHolder.databricks13_3.createSqlFactoryRegistry()
				.createSql(table.diff(distributed), SqlType.ALTER));
	}
}
