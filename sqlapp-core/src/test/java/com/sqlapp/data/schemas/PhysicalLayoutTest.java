package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import org.junit.jupiter.api.Test;

class PhysicalLayoutTest {
	private Table table() {
		Table table = new Table("events");
		table.getColumns().add(new Column("id"));
		table.getColumns().add(new Column("Event Time"));
		return table;
	}

	@Test
	void xmlCloneAndDifferencePreserveIndependentDesignsAndKeyOrder() throws Exception {
		Table original = table()
				.setClustering(Clustering.byColumns("Event Time", "id").setClusteringMethod(ClusteringMethod.SORTED))
				.setDistribution(Distribution.hash("id", "Event Time").setBucketCount(16))
				.setPartitioning(new Partitioning().setExpression("date_trunc('month', \"Event Time\")"));
		Table restored = SchemaUtils.readXml(new StringReader(original.asXml()));
		assertEquals(original, restored);
		assertEquals("date_trunc('month', \"Event Time\")", restored.getPartitioning().getExpression());
		assertSame(restored, restored.getClustering().getParent());
		assertSame(restored, restored.getDistribution().getParent());
		Table cloned = original.clone();
		assertEquals(original, cloned);
		assertSame(cloned.getColumns().get("id"), cloned.getDistribution().getColumns().get("id").getColumn());
		assertNotSame(original.getColumns().get("id"), cloned.getDistribution().getColumns().get("id").getColumn());
		cloned.setClustering(Clustering.byColumns("id", "Event Time").setClusteringMethod(ClusteringMethod.SORTED));
		assertNotEquals(original, cloned);
		assertTrue(original.diff(cloned).toString().contains("clustering"));
		cloned = original.clone().setDistribution(Distribution.hash("Event Time", "id").setBucketCount(16));
		assertNotEquals(original, cloned);
		assertTrue(original.diff(cloned).toString().contains("distribution"));
		cloned = original.clone();
		cloned.getPartitioning().setExpression("date_trunc('year', \"Event Time\")");
		assertTrue(original.diff(cloned).toString().contains("expression"));
	}

	@Test
	void aKeyMixesColumnsAndExpressionsInOrder() throws Exception {
		Table original = table();
		original.toPartitioning();
		original.getPartitioning().setPartitioningType(PartitioningType.Range);
		original.getPartitioning().getPartitioningColumns().add("id");
		original.getPartitioning().getPartitioningColumns().addExpression("date_trunc('month', \"Event Time\")");
		String xml = original.asXml();
		assertTrue(xml.contains("expression=\"date_trunc('month', &quot;Event Time&quot;)\""), xml);
		assertFalse(xml.contains("name=\"date_trunc"), xml);
		Table restored = SchemaUtils.readXml(new StringReader(xml));
		assertEquals(original, restored);
		ReferenceColumnCollection key = restored.getPartitioning().getPartitioningColumns();
		assertEquals(2, key.size());
		assertFalse(key.get(0).isExpression());
		assertEquals("id", key.get(0).getName());
		assertTrue(key.get(1).isExpression());
		assertEquals("date_trunc('month', \"Event Time\")", key.get(1).getExpression());
		assertNull(key.get(1).getColumn());
		Table cloned = original.clone();
		assertEquals(original, cloned);
		assertTrue(cloned.getPartitioning().getPartitioningColumns().get(1).isExpression());
		// a column and an expression of the same text differ
		Table column = table();
		column.toPartitioning();
		column.getPartitioning().setPartitioningType(PartitioningType.Range);
		column.getPartitioning().getPartitioningColumns().add("id");
		column.getPartitioning().getPartitioningColumns().add("date_trunc('month', \"Event Time\")");
		assertNotEquals(original, column);
		assertThrows(IllegalArgumentException.class,
				() -> original.getPartitioning().getPartitioningColumns().addExpression(" "));
	}

	@Test
	void theSameExpressionIsKeptAtEachPosition() throws Exception {
		Table twice = table();
		twice.toPartitioning();
		twice.getPartitioning().setPartitioningType(PartitioningType.Range);
		twice.getPartitioning().getPartitioningColumns().addExpression("date_trunc('month', \"Event Time\")");
		twice.getPartitioning().getPartitioningColumns().addExpression("date_trunc('month', \"Event Time\")");
		assertEquals(2, twice.getPartitioning().getPartitioningColumns().size());
		Table restored = SchemaUtils.readXml(new StringReader(twice.asXml()));
		assertEquals(2, restored.getPartitioning().getPartitioningColumns().size());
		assertEquals(twice, restored);
		assertEquals(2, twice.clone().getPartitioning().getPartitioningColumns().size());
		Table once = table();
		once.toPartitioning();
		once.getPartitioning().setPartitioningType(PartitioningType.Range);
		once.getPartitioning().getPartitioningColumns().addExpression("date_trunc('month', \"Event Time\")");
		assertNotEquals(twice, once);
		// the same column twice, which PostgreSQL also accepts
		Table columns = table();
		columns.toPartitioning();
		columns.getPartitioning().setPartitioningType(PartitioningType.Range);
		columns.getPartitioning().getPartitioningColumns().add("id");
		columns.getPartitioning().getPartitioningColumns().add("id");
		assertEquals(2, columns.getPartitioning().getPartitioningColumns().size());
		Table restoredColumns = SchemaUtils.readXml(new StringReader(columns.asXml()));
		assertEquals(2, restoredColumns.getPartitioning().getPartitioningColumns().size());
		assertEquals(columns, restoredColumns);
	}

	@Test
	void absentModesAndInvalidKeysAreNotGuessed() throws Exception {
		Table table = table();
		assertFalse(table.asXml().contains("<clustering"));
		assertFalse(table.asXml().contains("<distribution"));
		assertThrows(IllegalArgumentException.class, () -> Clustering.byColumns("missing").validateDefinition(table));
		assertThrows(IllegalArgumentException.class, () -> Clustering.byColumns("id", "id"));
		assertThrows(IllegalArgumentException.class,
				() -> Clustering.automatic().setExpression("id").validateDefinition(table));
		assertThrows(IllegalArgumentException.class, () -> new Distribution().validateDefinition(table));
		assertThrows(IllegalArgumentException.class,
				() -> Distribution.replicated().setBucketCount(2).validateDefinition(table));
		assertThrows(IllegalArgumentException.class, () -> Distribution.hash("id").setBucketCount(0));
		assertThrows(IllegalArgumentException.class,
				() -> new Partitioning(PartitioningType.Hash).setExpression("id").validateExpression());
		assertThrows(IllegalArgumentException.class, () -> new Partitioning().setExpression(" "));
		Clustering owned = Clustering.byColumns("id");
		table.setClustering(owned);
		assertThrows(IllegalArgumentException.class, () -> table().setClustering(owned));
	}

	@Test
	void projectionDistributionRemainsIndependentOfTableAndRuntimePlacement() throws Exception {
		Projection projection = new Projection("p").setDistribution(
				new Distribution().setDistributionType(DistributionType.EXPRESSION).setExpression("hash(id)"));
		projection.setTableName("events");
		projection.getColumns().add("id");
		Projection restored = new Projection();
		restored.loadXml(new StringReader(projection.asXml()));
		assertEquals(projection, restored);
		assertSame(restored, restored.getDistribution().getParent());
		Projection cloned = projection.clone();
		assertEquals(projection, cloned);
		assertSame(cloned, cloned.getDistribution().getParent());
	}
}
