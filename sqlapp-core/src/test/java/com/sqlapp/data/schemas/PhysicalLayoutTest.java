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
