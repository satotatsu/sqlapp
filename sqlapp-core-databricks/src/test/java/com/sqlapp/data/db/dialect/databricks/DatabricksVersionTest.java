package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.databricks.resolver.DatabricksDialectResolver;
import com.sqlapp.data.schemas.*;

class DatabricksVersionTest {
	@Test
	void unifiedRuntime18KeepsItsBoundaryAndCapabilitiesThroughXml() throws Exception {
		for (String version : new String[] { "18", "18 LTS", "18 lts", "18.x", "18.x-scala2.13" }) {
			var dialect = Databricks.fromServerVersion(version, false);
			assertInstanceOf(Databricks18_2.class, dialect);
			assertTrue(dialect.supportsTime(), version);
			assertTrue(dialect.supportsVariantMetadata(), version);
			assertTrue(dialect.supportsAutomaticClustering(), version);
			Schema schema = new Schema("s").setDialect(dialect);
			dialect.applyProductInfo(schema);
			assertEquals(18, schema.getProductMajorVersion());
			assertEquals(3, schema.getProductMinorVersion());
			Table table = new Table("times");
			schema.getTables().add(table);
			table.getColumns().add(new Column("at").setDataType(com.sqlapp.data.db.datatype.DataType.TIME));
			Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
			assertTrue(((Databricks) restored.getDialect()).supportsTime());
			assertTrue(((Databricks) restored.getDialect()).supportsUniqueConstraints());
			assertTrue(restored.getDialect().createSqlFactoryRegistry()
					.createSql(restored.getTables().getFirst(), com.sqlapp.data.db.sql.SqlType.CREATE).getFirst()
					.getSqlText().contains("TIME(6)"));
		}
		for (String version : new String[] { "18.0", "18.1", "18.2" })
			assertFalse(Databricks.fromServerVersion(version, false).supportsTime(), version);
	}

	@Test
	void unifiedRuntime19SupportsMajorAndApiNotationWithoutChangingWarehouseParsing() throws Exception {
		for (String version : new String[] { "19", "19 LTS", "19.x-scala2.13" }) {
			Schema schema = new Schema("s");
			var dialect = Databricks.fromServerVersion(version, false);
			schema.setDialect(dialect);
			dialect.applyProductInfo(schema);
			assertEquals(19, schema.getProductMajorVersion());
			assertEquals(0, schema.getProductMinorVersion());
			Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
			assertTrue(((Databricks) restored.getDialect()).supportsTime());
		}
		assertTrue(Databricks.fromServerVersion("2026.46", true).supportsTime());
		for (String invalid : new String[] { "17", "17 LTS", "19 beta", "18.x-malformed", "2026" })
			assertThrows(IllegalArgumentException.class, () -> Databricks.fromServerVersion(invalid, false));
		assertThrows(IllegalArgumentException.class, () -> Databricks.fromServerVersion("18 LTS", true));
		assertThrows(IllegalArgumentException.class, () -> Databricks.fromServerVersion(null, false));
	}

	@Test
	void resolvesUnifiedRuntimeFromExactlyOneCurrentVersionQuery() {
		int[] calls = { 0 }, closed = { 0 };
		var dialect = (Databricks) new DatabricksDialectResolver()
				.resolveDatabaseMetaData(metadata("18 LTS", null, null, calls, closed));
		assertTrue(dialect.supportsTime());
		assertEquals(1, calls[0]);
		assertEquals(2, closed[0]);
	}

	@Test
	void resolvesRuntimeBoundariesAndSqlWarehouseIndependently() {
		assertEquals(Databricks.class, Databricks.fromServerVersion("10.4.x-scala2.12", false).getClass());
		assertEquals(Databricks.class, Databricks.fromServerVersion("11.2", false).getClass());
		assertInstanceOf(Databricks11_3.class, Databricks.fromServerVersion("11.3", false));
		assertEquals(Databricks11_3.class, Databricks.fromServerVersion("13.2", false).getClass());
		assertEquals(Databricks13_3.class, Databricks.fromServerVersion("13.3", false).getClass());
		assertEquals(Databricks13_3.class, Databricks.fromServerVersion("14.0", false).getClass());
		assertInstanceOf(Databricks14_1.class, Databricks.fromServerVersion("14.1", false));
		assertInstanceOf(Databricks14_1.class, Databricks.fromServerVersion("2026.46", true));
		assertFalse(Databricks.fromServerVersion("2024.1", true).supportsConstraintMetadata());
		assertThrows(IllegalArgumentException.class, () -> Databricks.fromServerVersion("unknown", false));
	}

	@Test
	void storesActualServerIdentityForOfflineXmlResolution() throws Exception {
		Schema schema = new Schema("s");
		var d = Databricks.fromServerVersion("2026.46", true);
		schema.setDialect(d);
		d.applyProductInfo(schema);
		assertEquals("Databricks SQL", schema.getProductName());
		assertEquals(2026, schema.getProductMajorVersion());
		assertEquals(46, schema.getProductMinorVersion());
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		assertInstanceOf(Databricks14_1.class, restored.getDialect());
	}

	@Test
	void usesOneVersionQueryAndOnlyFallsBackForAnUnavailableRoutine() {
		int[] calls = { 0 }, closed = { 0 };
		var resolver = new DatabricksDialectResolver();
		assertInstanceOf(Databricks14_1.class,
				resolver.resolveDatabaseMetaData(metadata(null, "2026.46", null, calls, closed)));
		assertEquals(1, calls[0]);
		assertEquals(2, closed[0]);
		assertSame(DialectHolder.defaultDialect, resolver.resolveDatabaseMetaData(
				metadata(null, null, new SQLException("old runtime", "42883"), new int[] { 0 }, new int[] { 0 })));
		assertThrows(IllegalStateException.class, () -> resolver.resolveDatabaseMetaData(
				metadata(null, null, new SQLException("denied", "42501"), new int[] { 0 }, new int[] { 0 })));
	}

	private DatabaseMetaData metadata(String runtime, String sql, SQLException failure, int[] calls, int[] closed) {
		var cl = getClass().getClassLoader();
		Connection c = (Connection) Proxy.newProxyInstance(cl, new Class<?>[] { Connection.class }, (p, m, a) -> {
			if (!m.getName().equals("createStatement"))
				throw new AssertionError(m.getName());
			return Proxy.newProxyInstance(cl, new Class<?>[] { Statement.class }, (sp, sm, sa) -> {
				if (sm.getName().equals("setQueryTimeout"))
					return null;
				if (sm.getName().equals("close")) {
					closed[0]++;
					return null;
				}
				if (!sm.getName().equals("executeQuery"))
					throw new AssertionError(sm.getName());
				calls[0]++;
				if (failure != null)
					throw failure;
				boolean[] first = { true };
				return Proxy.newProxyInstance(cl, new Class<?>[] { ResultSet.class },
						(rp, rm, ra) -> switch (rm.getName()) {
						case "next" -> {
							boolean value = first[0];
							first[0] = false;
							yield value;
						}
						case "getString" -> ((Integer) ra[0]) == 1 ? runtime : sql;
						case "close" -> {
							closed[0]++;
							yield null;
						}
						default -> throw new AssertionError(rm.getName());
						});
			});
		});
		return (DatabaseMetaData) Proxy.newProxyInstance(cl, new Class<?>[] { DatabaseMetaData.class },
				(p, m, a) -> switch (m.getName()) {
				case "getDatabaseProductName" -> "SparkSQL";
				case "getDriverName" -> "DatabricksJDBC";
				case "getURL" -> "jdbc:databricks://example";
				case "getConnection" -> c;
				default -> throw new AssertionError(m.getName());
				});
	}
}
