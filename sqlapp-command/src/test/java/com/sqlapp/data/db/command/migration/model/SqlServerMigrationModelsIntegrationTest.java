/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.exceptions.CommandException;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Opt-in SQL Server command coverage; isolated schemas in an authorized test
 * DB.
 */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_SQLSERVER_MODELS_URL", matches = ".+")
class SqlServerMigrationModelsIntegrationTest {
	@TempDir
	Path directory;

	private ExecuteMigrationModelsCommand command(HikariDataSource database, String yaml) throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml);
		var command = new ExecuteMigrationModelsCommand();
		command.setConfigurationFile(directory.resolve("models.yaml").toFile());
		command.setDataSource(database);
		command.setCloseDataSource(false);
		return command;
	}

	@Test
	void confirmedCommitRetainsResultWhenSessionRestoreFails() throws Exception {
		connectionFailure(false);
	}

	@Test
	void uncertainCommitSkipsSessionRestoreAndAutoCommit() throws Exception {
		connectionFailure(true);
	}

	private void connectionFailure(boolean uncertain) throws Exception {
		try (var c = java.sql.DriverManager.getConnection(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_URL"),
				System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_USER"),
				System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_PASSWORD"))) {
			String schema = "failure_" + UUID.randomUUID().toString().replace("-", "");
			try (var s = c.createStatement()) {
				s.execute("CREATE SCHEMA [" + schema + "]");
			}
			var committed = new java.util.concurrent.atomic.AtomicBoolean();
			var restored = new java.util.concurrent.atomic.AtomicBoolean();
			var proxy = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { java.sql.Connection.class }, (p, method, args) -> {
						if (committed.get() && (method.getName().equals("createStatement")
								|| method.getName().equals("setAutoCommit"))) {
							restored.set(true);
							throw new java.sql.SQLException("simulated session restore failure");
						}
						try {
							Object result = method.invoke(c, args);
							if (method.getName().equals("commit")) {
								committed.set(true);
								if (uncertain)
									throw new java.sql.SQLException("simulated lost commit response");
							}
							return result;
						} catch (java.lang.reflect.InvocationTargetException e) {
							throw e.getCause();
						}
					});
			var model = new com.sqlapp.data.schemas.migration.MigrationModel("fact", schema, "SELECT 1 AS id",
					com.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE, java.util.Map.of());
			var plan = com.sqlapp.data.schemas.migration.MigrationModelPlan.of(java.util.List.of(model),
					java.util.List.of());
			var failure = assertThrows(MigrationModelTransactionException.class,
					() -> MigrationModelRunner.run(proxy, plan));
			assertEquals(uncertain ? MigrationModelTransactionException.Outcome.COMMIT_UNCERTAIN
					: MigrationModelTransactionException.Outcome.CONNECTION_RESTORE_FAILED, failure.outcome());
			assertEquals(!uncertain, restored.get());
			assertFalse(c.getAutoCommit());
			assertNull(failure.evidence().transactionId());
			if (!uncertain)
				assertTrue(failure.result().committed());
			c.rollback();
		}
	}

	@Test
	void structuralRebuildReviewAndDataTestRollbackReachTheCommandResult() throws Exception {
		try (var database = new HikariDataSource()) {
			database.setJdbcUrl(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_URL"));
			database.setUsername(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_USER"));
			database.setPassword(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_PASSWORD"));
			database.setMaximumPoolSize(1);
			String schema = "command_rebuild_" + UUID.randomUUID().toString().replace("-", "");
			try (var c = database.getConnection(); var s = c.createStatement()) {
				s.execute("CREATE SCHEMA [" + schema + "]");
			}
			String yaml = """
					models:
					  - name: fact
					    schema: %s
					    materialized: table
					    columns:
					      - {name: id, type: INT, notNull: true}
					      - {name: label, type: NVARCHAR(8)}
					    primaryKey: [id]
					    query: SELECT 1 AS id,N'one' AS label
					    dataTests:
					      - rowCount: {min: 1}
					  - name: child
					    schema: %s
					    query: SELECT * FROM /*$ref('fact')*/fact
					""".formatted(schema, schema);
			command(database, yaml).run();
			try (var c = database.getConnection(); var s = c.createStatement()) {
				s.execute("CREATE INDEX extra ON [" + schema + "].fact(label)");
			}
			String changed = yaml.replace("NVARCHAR(8)", "NVARCHAR(16)");
			assertThrows(RuntimeException.class, () -> command(database, changed).run());
			var failed = command(database, changed.replace("min: 1", "min: 2"));
			failed.setRebuildStructure(true);
			assertThrows(CommandException.class, failed::run);
			assertEquals(MigrationModelRunner.Status.ROLLED_BACK, failed.getResult().models().getFirst().status());
			try (var c = database.getConnection();
					var s = c.createStatement();
					var r = s.executeQuery("SELECT count(*) FROM sys.indexes WHERE object_id=OBJECT_ID(N'[" + schema
							+ "].fact') AND name='extra'")) {
				r.next();
				assertEquals(1, r.getInt(1));
			}
			var success = command(database, changed);
			success.setRebuildStructure(true);
			success.run();
			assertEquals(1, success.getRebuildReview().size());
			assertTrue(success.getRebuildReview().getFirst().contains("extra"));
			assertTrue(success.getResult().models().getFirst().message().contains("extra"));
			assertTrue(success.getResult().isSuccess());
		}
	}

	@Test
	void fixturesUnicodeBooleansAndUnknownExpressionsUseNativeSemantics() throws Exception {
		try (var database = new HikariDataSource()) {
			database.setJdbcUrl(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_URL"));
			database.setUsername(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_USER"));
			database.setPassword(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_PASSWORD"));
			database.setMaximumPoolSize(1);
			String schema = "tests_" + UUID.randomUUID().toString().replace("-", "");
			try (var c = database.getConnection(); var s = c.createStatement()) {
				s.execute("CREATE SCHEMA [" + schema + "]");
				s.execute("CREATE TABLE [" + schema + "].raw(id int NOT NULL,label nvarchar(8),flag bit,value int)");
				s.execute("INSERT INTO [" + schema + "].raw VALUES(1,N'漢字',1,10),(2,N'漢字',0,10)");
			}
			String yaml = """
					sources:
					  - name: raw
					    table: %s.raw
					models:
					  - name: fact
					    schema: %s
					    materialized: table
					    query: SELECT id,label,flag,value FROM /*$source('raw')*/raw
					    dataTests:
					      - acceptedValues: {column: label, values: [漢字]}
					      - acceptedValues: {column: flag, values: [true, false]}
					      - expression: value >= 0
					unitTests:
					  - name: fixture
					    model: fact
					    given:
					      raw:
					        columns: [id, label, flag, value]
					        rows: [[1, 漢字, true, 10]]
					    expect:
					      rows: [[1, 漢字, true, 10]]
					""".formatted(schema, schema);
			var first = command(database, yaml);
			first.run();
			assertTrue(first.getResult().isSuccess());
			try (var c = database.getConnection(); var s = c.createStatement()) {
				s.execute("UPDATE [" + schema + "].raw SET value=NULL WHERE id=2");
			}
			var failed = command(database, yaml);
			assertThrows(CommandException.class, failed::run);
			assertEquals(MigrationModelRunner.Status.ROLLED_BACK, failed.getResult().models().getFirst().status());
			try (var c = database.getConnection();
					var s = c.createStatement();
					var r = s.executeQuery("SELECT value FROM [" + schema + "].fact WHERE id=2")) {
				r.next();
				assertEquals(10, r.getInt(1));
				assertFalse(r.wasNull());
			}
		}
	}

	@Test
	void yamlColumnstoreBuildsAndDataTestFailureRollsBackWholeRun() throws Exception {
		try (var database = new HikariDataSource()) {
			database.setJdbcUrl(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_URL"));
			database.setUsername(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_USER"));
			database.setPassword(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_PASSWORD"));
			database.setMaximumPoolSize(1);
			String schema = "command_" + UUID.randomUUID().toString().replace("-", "");
			try (var c = database.getConnection(); var s = c.createStatement()) {
				s.execute("CREATE SCHEMA [" + schema + "]");
			}
			String yaml = """
					models:
					  - name: fact
					    schema: %s
					    materialized: incremental
					    storage: columnstore
					    columns:
					      - {name: id, type: INT, notNull: true}
					      - {name: value, type: INT}
					    primaryKey: [id]
					    query: SELECT 1 AS id, 10 AS value
					    dataTests:
					      - rowCount: {min: 1}
					  - name: summary
					    schema: %s
					    query: SELECT value FROM /*$ref('fact')*/fact
					""".formatted(schema, schema);
			var first = command(database, yaml);
			first.run();
			assertTrue(first.getResult().isSuccess());
			var failed = command(database, yaml.replace("10 AS value", "20 AS value").replace("min: 1", "min: 2"));
			failed.setFullRefresh(true);
			assertThrows(CommandException.class, failed::run);
			assertEquals(MigrationModelRunner.Status.ROLLED_BACK, failed.getResult().models().getFirst().status());
			try (var c = database.getConnection();
					var s = c.createStatement();
					var r = s.executeQuery("SELECT value FROM [" + schema + "].[summary]")) {
				r.next();
				assertEquals(10, r.getInt(1));
			}
			var refresh = command(database, yaml.replace("10 AS value", "20 AS value"));
			refresh.setFullRefresh(true);
			refresh.run();
			assertTrue(refresh.getResult().isSuccess());
		}
	}
}
