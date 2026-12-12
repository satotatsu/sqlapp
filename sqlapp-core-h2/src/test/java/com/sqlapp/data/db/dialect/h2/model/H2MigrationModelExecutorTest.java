/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.h2.model;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.h2.DialectHolder;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class H2MigrationModelExecutorTest {
	private MigrationModel view(String name, String sql) {
		return new MigrationModel(name, sql, Materialization.VIEW);
	}

	@Test
	void resolvesOnlyH2VersionTwoAndLater() {
		assertTrue(MigrationModelExecutorResolver.find(DialectHolder.defaultDialect).isEmpty());
		assertInstanceOf(H2MigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(DialectHolder.defaultDialect200));
		assertInstanceOf(H2MigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(DialectHolder.defaultDialect220));
	}

	@Test
	void createsAndRebuildsManagedViewsWithoutEvaluatingTheirRows() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:model-views")) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertFalse(executor.supportsTransactions());
			var model = view("Order", "SELECT 1 AS id");
			executor.validateModels(connection, List.of(model));
			executor.materialize(connection, model, model.sql());
			executor.materialize(connection, model, "SELECT 2 AS id");
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT * FROM \"Order\"")) {
				assertTrue(rows.next());
				assertEquals(2, rows.getInt(1));
			}
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE SEQUENCE evaluation_count START WITH 1");
				var deferred = view("deferred", "SELECT NEXT VALUE FOR evaluation_count AS id");
				executor.materialize(connection, deferred, deferred.sql());
				try (var rows = statement.executeQuery("SELECT NEXT VALUE FOR evaluation_count")) {
					assertTrue(rows.next());
					assertEquals(1, rows.getInt(1));
				}
			}
		}
	}

	@Test
	void refusesUnmanagedOutputsAndUnsupportedModesBeforeChangingAnyModel() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:model-preflight");
				var statement = connection.createStatement()) {
			statement.execute("CREATE VIEW \"existing\" AS SELECT 9 AS id");
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection,
					List.of(view("new_view", "SELECT 1"), view("existing", "SELECT 2"))));
			assertThrows(IllegalArgumentException.class,
					() -> executor.materialize(connection, view("existing", "SELECT 2"), "SELECT 2"));
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(
					view("new_view", "SELECT 1"),
					new MigrationModel("param", null, "SELECT 1", Materialization.VIEW, java.util.Map.of("n", 1)))));
			try (var rows = statement.executeQuery("SELECT * FROM \"existing\"")) {
				assertTrue(rows.next());
				assertEquals(9, rows.getInt(1));
			}
			assertThrows(java.sql.SQLException.class, () -> statement.executeQuery("SELECT * FROM \"new_view\""));
		}
	}

	@Test
	void rejectsBorrowedTransactionsAndCaseInsensitiveIdentifiers() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:model-transaction")) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = view("v", "SELECT 1");
			executor.validateModels(connection, List.of(model));
			connection.setAutoCommit(false);
			assertThrows(IllegalArgumentException.class,
					() -> executor.validateModels(connection, List.of(view("v", "SELECT 1"))));
			assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, model, model.sql()));
		}
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:model-case;CASE_INSENSITIVE_IDENTIFIERS=TRUE")) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertThrows(IllegalArgumentException.class,
					() -> executor.validateModels(connection, List.of(view("v", "SELECT 1"))));
		}
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:model-ignorecase;IGNORECASE=TRUE")) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertThrows(IllegalArgumentException.class,
					() -> executor.validateModels(connection, List.of(view("v", "SELECT 1"))));
		}
	}

	@Test
	void preflightCatalogReadsAreBatchedAcrossSelectedViews() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:model-batch")) {
			var catalogQueries = new java.util.concurrent.atomic.AtomicInteger();
			var counted = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { java.sql.Connection.class }, (proxy, method, args) -> {
						if (method.getName().equals("prepareStatement") && args[0].toString().startsWith("SELECT")
								&& args[0].toString().contains("INFORMATION_SCHEMA.")) {
							catalogQueries.incrementAndGet();
						}
						try {
							return method.invoke(connection, args);
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			var executor = new H2MigrationModelExecutor(DialectHolder.defaultDialect220);
			var models = java.util.stream.IntStream.range(0, 8).mapToObj(i -> view("model_" + i, "SELECT 1 AS id"))
					.toList();
			executor.validateModels(counted, models);
			for (var model : models)
				executor.materialize(counted, model, model.sql());
			assertEquals(6, catalogQueries.get());
		}
	}

	@Test
	void copiedOwnershipDoesNotAuthorizeAnotherModelOrSchema() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:model-owner");
				var statement = connection.createStatement()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = view("original", "SELECT 1 AS id");
			executor.materialize(connection, model, model.sql());
			statement.execute("ALTER VIEW \"original\" RENAME TO \"copied\"");
			assertThrows(IllegalArgumentException.class,
					() -> executor.materialize(connection, view("copied", "SELECT 2 AS id"), "SELECT 2 AS id"));
		}
	}

	@Test
	void incompatibleReplacementKeepsOriginalViewAndItsDependents() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:model-dependency");
				var statement = connection.createStatement()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = view("base", "SELECT 1 AS id");
			executor.materialize(connection, model, model.sql());
			statement.execute("CREATE VIEW child AS SELECT id FROM \"base\"");
			assertThrows(java.sql.SQLException.class,
					() -> executor.materialize(connection, model, "SELECT 2 AS other"));
			try (var rows = statement.executeQuery("SELECT * FROM child")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
			}
		}
	}
}
