/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.model;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.resolver.PostgresDialectResolver.PostgresVersionResolver;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class PostgresMigrationModelExecutorTest {
	@Test void providerUsesResolverBoundary() {
		var resolver = new PostgresVersionResolver();
		for (int major : List.of(10, 15, 18, 19))
			assertInstanceOf(PostgresMigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(resolver.getDialect(major, 0, null)));
		assertInstanceOf(PostgresMigrationModelExecutor.class,
			MigrationModelExecutorResolver.resolve(DialectHolder.postgreSQL95));
		assertThrows(IllegalArgumentException.class,
			() -> MigrationModelExecutorResolver.resolve(DialectHolder.postgreSQL94));
	}
	@Test void quotesNamesAndRequiresCallerTransaction() throws Exception {
		var executor = new PostgresMigrationModelExecutor(DialectHolder.postgreSQL95);
		assertTrue(executor.supportsTransactions());
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("あ".repeat(22)));
		assertEquals("\"a\"\"b\"", executor.identifier("a\"b"));
		var model = new MigrationModel("Order", "Mart", "SELECT 1", MigrationModel.Materialization.TABLE, Map.of());
		assertEquals("\"Mart\".\"Order\"", executor.relation(model));
		Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
			new Class<?>[]{Connection.class}, (proxy, method, args) -> {
				if (method.getName().equals("getAutoCommit")) return true;
				throw new AssertionError("Unexpected JDBC call: " + method.getName());
			});
		assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, model, "SELECT 1"));
	}
	@Test void fixtureEscapingDoesNotDependOnSessionStringSettings() {
		var executor = new PostgresMigrationModelExecutor(DialectHolder.postgreSQL95);
		var fixture = com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture.rows(
			List.of("s"), List.of(List.of("a'\\b")));
		assertTrue(executor.fixtureRelation(fixture).contains("E'a''\\\\b'"));
	}

	@Test void preflightUsesOneCatalogQueryForAllModels() throws Exception {
		List<String> queries = new ArrayList<>();
		ResultSet rows = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
			(proxy, method, args) -> method.getName().equals("next") ? false : null);
		Statement statement = (Statement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Statement.class},
			(proxy, method, args) -> { if (method.getName().equals("executeQuery")) { queries.add((String)args[0]); return rows; } return null; });
		Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
			(proxy, method, args) -> { if (method.getName().equals("createStatement")) return statement; throw new AssertionError(method); });
		var executor = new PostgresMigrationModelExecutor(DialectHolder.postgreSQL95);
		var models = List.of(new MigrationModel("a", "SELECT 1", null), new MigrationModel("b", "SELECT 2", null));
		executor.validateModels(connection, models);
		assertFalse(executor.incrementalState(connection, models.get(0)).exists());
		assertFalse(executor.incrementalState(connection, models.get(1)).exists());
		assertEquals(1, queries.size());
		assertTrue(queries.getFirst().contains("pg_depend"));
		assertFalse(queries.getFirst().contains("CASCADE"));
	}
	@Test void usesSameConnectionAndSavepointWithoutCommitting() throws Exception {
		for (boolean fail : List.of(false, true)) {
			List<String> executed = new ArrayList<>();
			List<String> transactions = new ArrayList<>();
			var savepoint = (Savepoint) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Savepoint.class}, (p,m,a) -> null);
			var rows = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ResultSet.class}, (p,m,a) -> m.getName().equals("next") ? false : null);
			var catalog = (Statement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Statement.class}, (p,m,a) -> m.getName().equals("executeQuery") ? rows : null);
			Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class}, (p,m,a) -> {
				return switch (m.getName()) {
					case "getAutoCommit" -> false;
					case "setSavepoint" -> savepoint;
					case "releaseSavepoint", "rollback" -> { assertSame(savepoint, a[0]); transactions.add(m.getName()); yield null; }
					case "createStatement" -> catalog;
					case "prepareStatement" -> {
						String sql = (String) a[0];
						yield Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PreparedStatement.class, org.postgresql.core.BaseStatement.class}, (sp,sm,sa) -> {
							if (sm.getName().equals("unwrap")) return sp;
							if (sm.getName().equals("executeWithFlags")) {
								assertEquals(org.postgresql.core.QueryExecutor.QUERY_EXECUTE_AS_SIMPLE, sa[0]);
								executed.add(sql);
								if (fail && sql.startsWith("CREATE TABLE")) throw new SQLException("simulated failure", "XX000");
								return false;
							}
							return null;
						});
					}
					default -> throw new AssertionError("Unexpected connection method (including commit): " + m.getName());
				};
			});
			var executor = new PostgresMigrationModelExecutor(DialectHolder.postgreSQL95);
			var model = new MigrationModel("output", "SELECT 1 AS id", MigrationModel.Materialization.TABLE);
			if (fail) assertThrows(SQLException.class, () -> executor.materialize(connection, model, model.sql()));
			else executor.materialize(connection, model, model.sql());
			assertTrue(executed.getFirst().startsWith("CREATE TEMP TABLE sqlapp_model_"));
			assertTrue(executed.getFirst().contains("ON COMMIT DROP"));
			if (fail) assertEquals(List.of("rollback", "releaseSavepoint"), transactions);
			else {
				assertEquals(List.of("releaseSavepoint"), transactions);
				assertTrue(executed.getLast().startsWith("DROP TABLE IF EXISTS pg_temp.sqlapp_model_"));
			}
		}
	}

}
