package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;

class DatabricksClusteringAlterTest {
	private final Databricks d = Databricks.fromServerVersion("2026.46", true);

	private Table table() {
		Table t = new Table("events").setCatalogName("c").setSchemaName("s");
		t.getColumns().add(new Column("Id").setDataType(DataType.INT));
		t.getColumns().add(new Column("Other").setDataType(DataType.INT));
		return t;
	}

	private String alter(Databricks dialect, Table a, Table b) {
		return dialect.createSqlFactoryRegistry().createSql(a.diff(b), SqlType.ALTER).getFirst().getSqlText();
	}

	@Test
	void addsChangesAndRemovesClusteringWithoutRebuilding() {
		Table a = table(), b = a.clone().setClustering(Clustering.byColumns("Id"));
		assertEquals("ALTER TABLE `c`.`s`.`events` CLUSTER BY (`Id`)", alter(d, a, b));
		Table auto = b.clone().setClustering(Clustering.automatic());
		assertTrue(alter(d, b, auto).endsWith("CLUSTER BY AUTO"));
		Table other = auto.clone().setClustering(Clustering.byColumns("Other", "Id"));
		assertTrue(alter(d, auto, other).endsWith("(`Other`, `Id`)"));
		assertTrue(alter(d, other, other.clone().setClustering(null)).endsWith("CLUSTER BY NONE"));
		assertTrue(alter(d, other, other.clone().setClustering(Clustering.none())).endsWith("CLUSTER BY NONE"));
		assertTrue(d.createSqlFactoryRegistry()
				.createSql(a.diff(a.clone().setClustering(Clustering.none())), SqlType.ALTER).isEmpty());
	}

	@Test
	void retainsVersionAndNativeLayoutValidation() {
		Table a = table(), b = a.clone().setClustering(Clustering.byColumns("Id"));
		assertThrows(UnsupportedOperationException.class, () -> alter(DialectHolder.databricks11_3, a, b));
		assertTrue(alter(DialectHolder.databricks13_3, a, b).contains("CLUSTER BY"));
		assertThrows(UnsupportedOperationException.class, () -> alter(Databricks.fromServerVersion("15.3", false), a,
				a.clone().setClustering(Clustering.automatic())));
		assertThrows(IllegalArgumentException.class,
				() -> alter(d, a, a.clone().setClustering(Clustering.byColumns("missing"))));
		assertThrows(UnsupportedOperationException.class, () -> alter(d, a,
				a.clone().setClustering(Clustering.byColumns("Id").setClusteringMethod(ClusteringMethod.SORTED))));
		Table streaming = a.clone();
		streaming.getSpecifics().put("databricks.table_type", "STREAMING_TABLE");
		assertThrows(UnsupportedOperationException.class,
				() -> alter(d, streaming, streaming.clone().setClustering(Clustering.byColumns("Id"))));
	}

	@Test
	void comparesNativeClusteringDifferencesWithoutIgnoringOtherProperties() {
		Table before = table().setClustering(Clustering.byColumns("Id"));
		before.setDefinition(
				"CREATE TABLE c.s.events (Id INT, Other INT) USING DELTA CLUSTER BY (Id) TBLPROPERTIES ('custom'='keep')");
		Table after = before.clone().setClustering(Clustering.byColumns("Other"));
		after.setDefinition(
				"CREATE TABLE c.s.events (Id INT, Other INT) USING DELTA CLUSTER BY (Other) TBLPROPERTIES ('custom'='keep')");
		assertTrue(alter(d, before, after).contains("CLUSTER BY (`Other`)"));
		after.setDefinition(
				"CREATE TABLE c.s.events (Id INT, Other INT) USING DELTA CLUSTER BY (Other) TBLPROPERTIES ('custom'='changed')");
		assertThrows(UnsupportedOperationException.class, () -> alter(d, before, after));
		Table bad = before.clone().setClustering(Clustering.none().setExpression("Id"));
		assertThrows(IllegalArgumentException.class, () -> alter(d, before, bad));
	}

}
