package com.sqlapp.data.db.dialect.vertica;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class VerticaPhysicalLayoutTest {
	private Table table() {
		Table table = new Table("events");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("Event Time").setDataType(DataType.TIMESTAMP));
		return table;
	}

	private String create(Table table) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst()
				.getSqlText();
	}

	@Test
	void generatesIndependentSortedSegmentedAndPartitionedDesigns() {
		Table table = table()
				.setClustering(Clustering.byColumns("Event Time", "id").setClusteringMethod(ClusteringMethod.SORTED))
				.setDistribution(Distribution.hash("id"))
				.setPartitioning(new Partitioning().setExpression("date_trunc('month', \"Event Time\")"));
		String sql = create(table);
		assertTrue(sql.contains("ORDER BY \"Event Time\""), sql);
		assertTrue(sql.replaceAll("\\s+", "").contains("SEGMENTEDBYHASH(\"id\")ALLNODES"), sql);
		assertTrue(sql.contains("PARTITION BY date_trunc('month', \"Event Time\")"), sql);
		table.setDistribution(Distribution.replicated());
		assertTrue(create(table).contains("UNSEGMENTED ALL NODES"));
	}

	@Test
	void unsupportedAndConflictingSettingsFailBeforeSqlIsReturned() {
		Table table = table().setDistribution(Distribution.hash("id").setBucketCount(8));
		assertThrows(UnsupportedOperationException.class, () -> create(table));
		table.setDistribution(null)
				.setClustering(Clustering.byColumns("id").setClusteringMethod(ClusteringMethod.LIQUID));
		assertThrows(UnsupportedOperationException.class, () -> create(table));
		table.setClustering(Clustering.byColumns("id"));
		table.getClustering().getColumns().getFirst().setOrder(Order.Desc);
		assertThrows(UnsupportedOperationException.class, () -> create(table));
		table.setClustering(new Clustering().setExpression("id + 1"));
		assertThrows(UnsupportedOperationException.class, () -> create(table));
		table.setClustering(null).setPartitioning(new Partitioning().setExpression("id"));
		table.getSpecifics().put("PARTITION_EXPRESSION", "id + 1");
		assertThrows(IllegalArgumentException.class, () -> create(table));
	}
}
