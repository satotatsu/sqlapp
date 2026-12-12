/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.command.migration.model.MigrationModelRunner;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

/** Only owned disposable databases; no external connection configuration. */
class ClickHousePublicationPreflightIntegrationTest extends ClickHouseDockerTestSupport {
	@Test
	void dependentMaterializedViewsRejectTheWholePlanBeforeAnyOutputChanges() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			for (String name : List.of("first_model", "protected_model"))
				executor.materialize(connection, model(name, database, 1), "SELECT toInt32(1) AS id");
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE MATERIALIZED VIEW " + database
						+ ".dependent ENGINE=MergeTree ORDER BY id AS SELECT id FROM " + database + ".protected_model");
				var plan = MigrationModelPlan.of(
						List.of(model("first_model", database, 2), model("protected_model", database, 2)), List.of());
				var failure = assertThrows(IllegalArgumentException.class,
						() -> MigrationModelRunner.run(connection, plan));
				assertTrue(failure.getMessage().contains("dependent materialized views"), failure.getMessage());
				assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".first_model"));
				assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".protected_model"));
				assertNoStages(connection, database);
				statement.execute("INSERT INTO " + database + ".protected_model VALUES(7)");
				assertEquals("7", scalar(connection, "SELECT id FROM " + database + ".dependent"));
			}
		});
	}

	@Test
	void rowPoliciesRejectTheWholePlanWithoutRemovingThePolicy() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			for (String name : List.of("first_model", "protected_model"))
				executor.materialize(connection, model(name, database, 1), "SELECT toInt32(1) AS id");
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE ROW POLICY guarded_policy ON " + database
						+ ".protected_model FOR SELECT USING id > 0 TO ALL");
				try {
					var plan = MigrationModelPlan.of(
							List.of(model("first_model", database, 2), model("protected_model", database, 2)),
							List.of());
					var failure = assertThrows(IllegalArgumentException.class,
							() -> MigrationModelRunner.run(connection, plan));
					assertTrue(failure.getMessage().contains("row policies"), failure.getMessage());
					assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".first_model"));
					assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".protected_model"));
					assertEquals("1", scalar(connection, "SELECT count() FROM system.row_policies WHERE database='"
							+ database + "' AND `table`='protected_model'"));
					assertNoStages(connection, database);
				} finally {
					statement.execute("DROP ROW POLICY guarded_policy ON " + database + ".protected_model");
				}
			}
		});
	}

	@Test
	void protectionsAddedDuringTheBuildAreRecheckedBeforePublication() throws Exception {
		for (boolean policy : List.of(false, true))
			withDatabase((connection, database) -> {
				var executor = MigrationModelExecutorResolver.resolve(connection);
				executor.materialize(connection, model("protected_model", database, 1), "SELECT toInt32(1) AS id");
				var added = new AtomicBoolean();
				var changing = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
						new Class<?>[] { Connection.class }, (proxy, method, args) -> {
							try {
								Object result = method.invoke(connection, args);
								if (!method.getName().equals("prepareStatement")
										|| !args[0].toString().startsWith("CREATE TABLE "))
									return result;
								return Proxy.newProxyInstance(getClass().getClassLoader(),
										new Class<?>[] { PreparedStatement.class }, (p, operation, parameters) -> {
											try {
												Object answer = operation.invoke(result, parameters);
												if (operation.getName().equals("execute")
														&& added.compareAndSet(false, true))
													try (var statement = connection.createStatement()) {
														statement.execute(policy ? "CREATE ROW POLICY late_policy ON "
																+ database
																+ ".protected_model FOR SELECT USING id > 0 TO ALL"
																: "CREATE MATERIALIZED VIEW " + database
																		+ ".late_dependency ENGINE=MergeTree ORDER BY id AS SELECT id FROM "
																		+ database + ".protected_model");
													}
												return answer;
											} catch (InvocationTargetException failure) {
												throw failure.getCause();
											}
										});
							} catch (InvocationTargetException failure) {
								throw failure.getCause();
							}
						});
				try {
					var replacement = model("protected_model", database, 2);
					var failure = assertThrows(IllegalArgumentException.class,
							() -> executor.materialize(changing, replacement, replacement.sql()));
					assertTrue(failure.getMessage().contains(policy ? "row policies" : "dependent materialized views"),
							failure.getMessage());
					assertTrue(added.get());
					assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".protected_model"));
					assertNoStages(connection, database);
				} finally {
					if (policy && added.get())
						try (var statement = connection.createStatement()) {
							statement.execute("DROP ROW POLICY late_policy ON " + database + ".protected_model");
						}
				}
			});
	}

	@Test
	void preflightIsBatchedAndMatchesExactSchemaTablePairs() throws Exception {
		withDatabase((connection, database) -> {
			String other = database + "_other";
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE " + other + " ENGINE=Atomic");
				try {
					var executor = MigrationModelExecutorResolver.resolve(connection);
					var left = model("left_model", database, 1);
					var right = model("right_model", other, 1);
					executor.materialize(connection, left, left.sql());
					executor.materialize(connection, right, right.sql());
					statement.execute("CREATE TABLE " + database + ".right_model(id Int32) ENGINE=Memory");
					statement.execute("CREATE MATERIALIZED VIEW " + database
							+ ".unselected_dependency ENGINE=MergeTree ORDER BY id AS SELECT id FROM " + database
							+ ".right_model");
					statement.execute("CREATE ROW POLICY unselected_policy ON " + database
							+ ".right_model FOR SELECT USING id > 0 TO ALL");
					try {
						var catalogQueries = new ArrayList<String>();
						var recording = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { Connection.class }, (proxy, method, args) -> {
									if (method.getName().equals("prepareStatement")
											&& args[0].toString().contains("system."))
										catalogQueries.add(args[0].toString());
									try {
										return method.invoke(connection, args);
									} catch (InvocationTargetException failure) {
										throw failure.getCause();
									}
								});
						executor.validateModels(recording, List.of(left));
						int one = catalogQueries.size();
						assertEquals(2, one);
						catalogQueries.clear();
						executor.validateModels(recording, List.of(left, right));
						assertEquals(one, catalogQueries.size(), catalogQueries.toString());
					} finally {
						statement.execute("DROP ROW POLICY unselected_policy ON " + database + ".right_model");
					}
				} finally {
					statement.execute("DROP DATABASE " + other + " SYNC");
				}
			}
		});
	}

	private MigrationModel model(String name, String database, int value) {
		return new MigrationModel(name, database, "SELECT toInt32(" + value + ") AS id",
				MigrationModel.Materialization.TABLE, Map.of());
	}

	private void assertNoStages(Connection connection, String database) throws Exception {
		assertEquals("0", scalar(connection, "SELECT count() FROM system.tables WHERE database='" + database
				+ "' AND startsWith(name,'_sqlapp_model_')"));
	}

	private String scalar(Connection connection, String sql) throws Exception {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getString(1);
		}
	}

	private interface DatabaseTest {
		void run(Connection connection, String database) throws Exception;
	}

	private void withDatabase(DatabaseTest test) throws Exception {
		String database = "sqlapp_test_model_guard_" + UUID.randomUUID().toString().replace("-", "");
		try (var connection = DriverManager.getConnection(sourceUrl(), "default", "");
				var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database + " ENGINE=Atomic");
			try {
				test.run(connection, database);
			} finally {
				statement.execute("DROP DATABASE " + database + " SYNC");
			}
		}
	}
}
