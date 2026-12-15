/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;

/** Embedded HSQLDB only; no external database or credentials. */
class HsqlMigrationModelsTest {
	@Test
	void commandBuildsTableIncrementalAndViewChainTwiceAndRequiresRefreshForChangedLineage(
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		String url = "jdbc:hsqldb:mem:" + java.util.UUID.randomUUID();
		var dataSource = new org.hsqldb.jdbc.JDBCDataSource();
		dataSource.setURL(url);
		dataSource.setUser("SA");
		dataSource.setPassword("");
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE EVENTS(ID INT PRIMARY KEY, AMOUNT DECIMAL(8,2), REVISION INT)");
			statement.execute("INSERT INTO EVENTS VALUES(1, 10.25, 1)");
			String yaml = """
					sources:
					  - name: raw
					    table: EVENTS
					models:
					  - name: STAGED
					    materialized: table
					    query: SELECT ID, AMOUNT, REVISION FROM /*$source*/raw
					  - name: FACT
					    materialized: incremental
					    columns:
					      - {name: ID, type: INT}
					      - {name: AMOUNT, type: "DECIMAL(8,2)"}
					      - {name: REVISION, type: INT}
					    primaryKey: [ID]
					    query: |
					      SELECT ID, AMOUNT, REVISION FROM /*$ref*/STAGED
					      /*if isIncremental*/
					      WHERE REVISION > (SELECT COALESCE(MAX(REVISION), 0) FROM /*$ref*/FACT)
					      /*end*/
					    dataTests:
					      - expression: AMOUNT > 0
					  - name: TOTAL
					    query: SELECT SUM(AMOUNT) AS AMOUNT FROM /*$ref*/FACT
					""";
			var file = directory.resolve("models.yaml");
			java.nio.file.Files.writeString(file, yaml, java.nio.charset.StandardCharsets.UTF_8);
			for (int i = 0; i < 2; i++) {
				var command = new ExecuteMigrationModelsCommand();
				command.setDataSource(dataSource);
				command.setCloseDataSource(false);
				command.setConfigurationFile(file.toFile());
				command.run();
				assertTrue(command.getResult().isSuccess());
				assertFalse(command.getResult().transactional());
				if (i == 0)
					statement.execute(
							"UPDATE EVENTS SET AMOUNT=20.25, REVISION=2; INSERT INTO EVENTS VALUES(2, 30.50, 2)");
			}
			try (var rows = statement.executeQuery("SELECT AMOUNT FROM \"TOTAL\"")) {
				assertTrue(rows.next());
				assertEquals(new java.math.BigDecimal("50.75"), rows.getBigDecimal(1));
			}
			java.nio.file.Files.writeString(file,
					yaml.replace("SELECT ID, AMOUNT, REVISION FROM /*$ref*/STAGED",
							"SELECT ID, AMOUNT + 1 AS AMOUNT, REVISION FROM /*$ref*/STAGED"),
					java.nio.charset.StandardCharsets.UTF_8);
			var changed = new ExecuteMigrationModelsCommand();
			changed.setDataSource(dataSource);
			changed.setCloseDataSource(false);
			changed.setConfigurationFile(file.toFile());
			assertThrows(Exception.class, changed::run);
			changed.setFullRefresh(true);
			changed.run();
			assertTrue(changed.getResult().isSuccess());
			try (var rows = statement.executeQuery("SELECT AMOUNT FROM \"TOTAL\"")) {
				assertTrue(rows.next());
				assertEquals(new java.math.BigDecimal("52.75"), rows.getBigDecimal(1));
			}
		}
	}

	@Test
	void runnerBuildsAndRebuildsViewDependencies() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:hsqldb:mem:runner-hsql-views;shutdown=true", "SA",
				"")) {
			var plan = MigrationModelPlan.of(
					List.of(new MigrationModel("base", "SELECT 1 AS id FROM (VALUES(0))", Materialization.VIEW),
							new MigrationModel("child", "SELECT id FROM /*$ref*/base", Materialization.VIEW)),
					List.of());
			for (int i = 0; i < 2; i++) {
				var result = MigrationModelRunner.run(connection, plan);
				assertTrue(result.isSuccess());
				assertFalse(result.transactional());
				assertTrue(result.hasPublishedModels());
			}
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT * FROM \"child\"")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
			}
		}
	}

	@Test
	void laterFailureRetainsEarlierPublicationAndSkipsRemainingModels() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:hsqldb:mem:runner-hsql-failure;shutdown=true", "SA",
				"")) {
			var plan = MigrationModelPlan.of(
					List.of(new MigrationModel("first", "SELECT 1 AS id FROM (VALUES(0))", Materialization.VIEW),
							new MigrationModel("bad", "SELECT * FROM missing_input", Materialization.VIEW),
							new MigrationModel("last", "SELECT 3 AS id FROM (VALUES(0))", Materialization.VIEW)),
					List.of());
			var result = MigrationModelRunner.run(connection, plan);
			assertFalse(result.isSuccess());
			assertFalse(result.transactional());
			assertTrue(result.hasPublishedModels());
			assertEquals(
					List.of(MigrationModelRunner.Status.SUCCESS, MigrationModelRunner.Status.FAILED,
							MigrationModelRunner.Status.SKIPPED),
					result.models().stream().map(m -> m.status()).toList());
			assertTrue(connection.getAutoCommit());
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT * FROM \"first\"")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
			}
		}
	}

	@Test
	void failedDataTestDoesNotClaimRollbackOfPublishedView() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:hsqldb:mem:runner-hsql-data-test;shutdown=true", "SA",
				"")) {
			var plan = MigrationModelPlan.of(
					List.of(new MigrationModel("output", "SELECT 1 AS id FROM (VALUES(0))", Materialization.VIEW)),
					List.of());
			var test = new MigrationModelDataTest("positive", "output", MigrationModelDataTest.Kind.EXPRESSION,
					List.of(), List.of(), null, List.of(), "id > 1", null, null, null,
					MigrationModelDataTest.Severity.ERROR);
			var result = MigrationModelRunner.run(connection, plan, plan.models(),
					new MigrationModelRunner.Options(false, List.of(test)));
			assertFalse(result.isSuccess());
			assertFalse(result.dataTests().isSuccess());
			assertEquals(MigrationModelRunner.Status.SUCCESS, result.models().getFirst().status());
			assertTrue(result.hasPublishedModels());
		}
	}

	@Test
	void unsupportedConfigurationRejectsWholeSelectionBeforePublication() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:hsqldb:mem:runner-hsql-unsupported;shutdown=true", "SA",
				"")) {
			var plan = MigrationModelPlan
					.of(List.of(new MigrationModel("first", "SELECT 1 AS id FROM (VALUES(0))", Materialization.VIEW),
							new MigrationModel("param", null, "SELECT 2 AS id FROM (VALUES(0))", Materialization.VIEW,
									java.util.Map.of("n", 1))),
							List.of());
			assertThrows(IllegalArgumentException.class, () -> MigrationModelRunner.run(connection, plan));
			try (var statement = connection.createStatement()) {
				assertThrows(java.sql.SQLException.class, () -> statement.executeQuery("SELECT * FROM \"first\""));
			}
		}
	}
}
