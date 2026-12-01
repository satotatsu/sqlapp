package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.databricks.resolver.DatabricksDialectResolver;
import com.sqlapp.data.schemas.*;

class DatabricksVersionTest {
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
