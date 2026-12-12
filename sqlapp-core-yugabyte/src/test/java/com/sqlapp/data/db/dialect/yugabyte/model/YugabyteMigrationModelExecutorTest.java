/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.yugabyte.model;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class YugabyteMigrationModelExecutorTest {
	@Test
	void providerKeepsProductAndEngineBoundaries() {
		var provider = new YugabyteMigrationModelExecutorProvider();
		assertTrue(provider.supports(new com.sqlapp.data.db.dialect.yugabyte.Yugabyte15()));
		assertFalse(provider.supports(new com.sqlapp.data.db.dialect.yugabyte.Yugabyte11()));
		assertFalse(provider.supports(com.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL110));
		assertInstanceOf(YugabyteMigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(new com.sqlapp.data.db.dialect.yugabyte.Yugabyte15()));
	}

	@Test
	void rejectsMissingDisabledOrReadOnlyServerCapabilitiesBeforeCatalogAccess() throws Exception {
		for (int invalid = 0; invalid < 4; invalid++) {
			String[] settings = { "on", "off", "on", "off" };
			settings[invalid] = invalid == 0 || invalid == 2 ? "off" : "on";
			assertRejected(settings);
			settings[invalid] = null;
			assertRejected(settings);
		}
	}

	private void assertRejected(String[] settings) throws Exception {
		var rows = (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.ResultSet.class }, (p, m, a) -> switch (m.getName()) {
				case "next" -> true;
				case "getString" -> settings[(Integer) a[0] - 1];
				case "close" -> null;
				default -> throw new AssertionError(m);
				});
		var statement = (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.Statement.class }, (p, m, a) -> switch (m.getName()) {
				case "executeQuery" -> rows;
				case "close" -> null;
				default -> throw new AssertionError(m);
				});
		var connection = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.Connection.class }, (p, m, a) -> switch (m.getName()) {
				case "isReadOnly" -> false;
				case "createStatement" -> statement;
				default -> throw new AssertionError(m);
				});
		var executor = new YugabyteMigrationModelExecutor(new com.sqlapp.data.db.dialect.yugabyte.Yugabyte15());
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection,
				java.util.List.of(new com.sqlapp.data.schemas.migration.MigrationModel("test", "SELECT 1", null))));
	}

}
