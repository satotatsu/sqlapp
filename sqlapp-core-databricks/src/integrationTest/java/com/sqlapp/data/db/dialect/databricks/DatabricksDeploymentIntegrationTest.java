package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksDeployment;

class DatabricksDeploymentIntegrationTest {
	@Test
	void deploysNativeTablesFunctionsAndViewsToAnotherSchemaWithoutMutatingSource() throws Exception {
		DatabricksLiveSupport.withSchema((connection, d, sourceScope) -> {
			String source = d.getObjectFullName(sourceScope.getCatalogName(), sourceScope.getName());
			try (var st = connection.createStatement()) {
				st.setQueryTimeout(180);
				st.execute("CREATE TABLE " + source
						+ ".EMPLOYEES (`MiXeD` INT, `Payload` STRUCT<CaseField:STRING>) USING DELTA TBLPROPERTIES ('deployment.test'='keep')");
				st.execute("INSERT INTO " + source + ".EMPLOYEES VALUES (7,named_struct('CaseField','source'))");
				st.execute("CREATE FUNCTION " + source + ".PLUS_ONE(x INT) RETURNS INT LANGUAGE SQL RETURN x+1");
				st.execute("CREATE VIEW " + source + ".REPORT AS SELECT " + source
						+ ".PLUS_ONE(MiXeD) AS Result, Payload.CaseField AS CaseField, '" + sourceScope.getName()
						+ "' AS Literal FROM " + source + ".EMPLOYEES");
				var reader = d.getCatalogReader().getSchemaReader();
				reader.setCatalogName(sourceScope.getCatalogName());
				reader.setSchemaName(sourceScope.getName());
				Schema model = reader.getAllFull(connection).getFirst();
				String original = model.asXml();
				DatabricksLiveSupport.withSchema((targetConnection, targetDialect, targetScope) -> {
					Schema deployed = DatabricksDeployment.prepare(model, targetDialect,
							targetScope.getCatalogName().toUpperCase(java.util.Locale.ROOT),
							targetScope.getName().toUpperCase(java.util.Locale.ROOT), java.util.Map.of());
					SqlFactory<Schema> factory = targetDialect.createSqlFactoryRegistry().getSqlFactory(deployed,
							SqlType.CREATE);
					factory.getOptions().setCreateIfNotExists(true);
					try (var target = targetConnection.createStatement()) {
						target.setQueryTimeout(180);
						for (var operation : factory.createSql(deployed))
							target.execute(operation.getSqlText());
						String name = targetDialect.getObjectFullName(targetScope.getCatalogName(),
								targetScope.getName());
						target.execute(
								"INSERT INTO " + name + ".employees VALUES (98,named_struct('CaseField','target'))");
						try (var rs = target.executeQuery("SELECT Result,CaseField,Literal FROM " + name + ".report")) {
							assertTrue(rs.next());
							assertEquals(99, rs.getInt(1));
							assertEquals("target", rs.getString(2));
							assertEquals(sourceScope.getName(), rs.getString(3));
						}
						var tables = targetDialect.getCatalogReader().getSchemaReader().getTableReader();
						tables.setCatalogName(targetScope.getCatalogName());
						tables.setSchemaName(targetScope.getName());
						tables.setObjectName("employees");
						Table read = tables.getAllFull(targetConnection).getFirst();
						assertEquals("MiXeD", read.getColumns().getFirst().getName());
						assertTrue(read.getColumns().get("Payload").getDataTypeName().contains("CaseField"));
						assertTrue(String.join("", read.getDefinition()).contains("deployment.test"));
					}
				});
				assertEquals(original, model.asXml());
				try (var rs = st.executeQuery("SELECT MiXeD FROM " + source + ".EMPLOYEES")) {
					assertTrue(rs.next());
					assertEquals(7, rs.getInt(1));
				}
				System.out.println("LIVE_DEPLOYMENT_NAMES_REFERENCES_NATIVE_OPTIONS=PASS");
			}
		});
	}

	@Test
	void changesClusteringThroughModelDifferencesWithoutRecreatingData() throws Exception {
		DatabricksLiveSupport.withSchema((connection, d, scope) -> {
			Table table = new Table("clustered").setDialect(d).setCatalogName(scope.getCatalogName())
					.setSchemaName(scope.getName());
			table.getColumns().add(new Column("Id").setDataType(DataType.INT));
			table.getColumns().add(new Column("Other").setDataType(DataType.INT));
			table.setClustering(Clustering.byColumns("Id"));
			var registry = d.createSqlFactoryRegistry();
			try (var st = connection.createStatement()) {
				st.setQueryTimeout(180);
				for (var op : registry.createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				String name = d.getObjectFullName(scope.getCatalogName(), scope.getName(), "clustered");
				st.execute("INSERT INTO " + name + " VALUES (1,7),(2,8),(3,9)");
				var reader = d.getCatalogReader().getSchemaReader().getTableReader();
				reader.setCatalogName(scope.getCatalogName());
				reader.setSchemaName(scope.getName());
				reader.setObjectName("clustered");
				Table before = reader.getAllFull(connection).getFirst();
				for (Clustering value : new Clustering[] { Clustering.byColumns("Other"), Clustering.automatic(),
						Clustering.none(), Clustering.byColumns("Id") }) {
					Table after = before.clone().setClustering(value);
					var operations = registry.createSql(before.diff(after), SqlType.ALTER);
					assertEquals(1, operations.size());
					assertTrue(operations.getFirst().getSqlText().contains(" CLUSTER BY "));
					st.execute(operations.getFirst().getSqlText());
					Table read = reader.getAllFull(connection).getFirst();
					if (value.getClusteringMode() == ClusteringMode.NONE)
						assertTrue(read.getClustering() == null
								|| read.getClustering().getClusteringMode() == ClusteringMode.NONE);
					else {
						assertEquals(value.getClusteringMode(), read.getClustering().getClusteringMode());
						if (value.getClusteringMode() == ClusteringMode.EXPLICIT)
							assertEquals(value.getColumns().getFirst().getName(),
									read.getClustering().getColumns().getFirst().getName());
					}
					try (var rs = st.executeQuery("SELECT count(*),sum(Id),sum(Other) FROM " + name)) {
						assertTrue(rs.next());
						assertEquals(3, rs.getInt(1));
						assertEquals(6, rs.getInt(2));
						assertEquals(24, rs.getInt(3));
					}
					before = read;
				}
				System.out.println("LIVE_CLUSTERING_ALTER_KEYS_AUTO_NONE=PASS");
			}
		});
	}
}
