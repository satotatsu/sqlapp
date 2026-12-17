/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;

/**
 * Only private in-memory/temporary-file databases; no external SQLite files.
 */
class SqliteMigrationModelsTest {
	@Test
	void yamlBuildsTableIncrementalAndViewTwiceAndRequiresRefreshForLineage(
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		try (var dataSource = new com.zaxxer.hikari.HikariDataSource()) {
			dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("models.db"));
			dataSource.setMaximumPoolSize(2);
			try (var c = dataSource.getConnection(); var s = c.createStatement()) {
				s.execute("CREATE TABLE EVENTS(ID INTEGER PRIMARY KEY, AMOUNT INTEGER, REVISION INTEGER)");
				s.execute("INSERT INTO EVENTS VALUES(1,100,1)");
			}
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
					      - {name: AMOUNT, type: INT}
					      - {name: REVISION, type: INT}
					    primaryKey: [ID]
					    query: |
					      SELECT ID, AMOUNT, REVISION FROM /*$ref*/STAGED
					      /*if isIncremental*/
					      WHERE REVISION > (SELECT COALESCE(MAX(REVISION),0) FROM /*$ref*/FACT)
					      /*end*/
					    dataTests:
					      - expression: AMOUNT > 0
					  - name: TOTAL
					    query: SELECT SUM(AMOUNT) AS AMOUNT FROM /*$ref*/FACT
					unitTests:
					  - name: staged-rows
					    model: STAGED
					    given:
					      raw:
					        columns: [ID, AMOUNT, REVISION]
					        rows: [[1, 100, 1], [2, 200, 1]]
					    expect:
					      rows: [[1, 100, 1], [2, 200, 1]]
					  - name: staged-empty
					    model: STAGED
					    given:
					      raw:
					        columns: [ID, AMOUNT, REVISION]
					        rows: []
					    expect:
					      rows: []
					""";
			var file = directory.resolve("models.yaml");
			java.nio.file.Files.writeString(file, yaml);
			var command = new ExecuteMigrationModelsCommand();
			command.setDataSource(dataSource);
			command.setCloseDataSource(false);
			command.setConfigurationFile(file.toFile());
			for (int i = 0; i < 2; i++) {
				command.run();
				assertTrue(command.getResult().isSuccess());
				assertTrue(command.getResult().transactional());
				if (i == 0)
					try (var c = dataSource.getConnection(); var s = c.createStatement()) {
						s.execute("UPDATE EVENTS SET AMOUNT=200,REVISION=2");
						s.execute("INSERT INTO EVENTS VALUES(2,300,2)");
					}
			}
			try (var c = dataSource.getConnection();
					var s = c.createStatement();
					var rows = s.executeQuery("SELECT AMOUNT FROM TOTAL")) {
				assertTrue(rows.next());
				assertEquals(500, rows.getInt(1));
			}
			java.nio.file.Files.writeString(file, yaml.replace("SELECT ID, AMOUNT, REVISION FROM /*$ref*/STAGED",
					"SELECT ID, AMOUNT+1 AS AMOUNT, REVISION FROM /*$ref*/STAGED"));
			assertThrows(Exception.class, command::run);
			command.setFullRefresh(true);
			command.run();
			assertTrue(command.getResult().isSuccess());
			try (var c = dataSource.getConnection();
					var s = c.createStatement();
					var rows = s.executeQuery("SELECT AMOUNT FROM TOTAL")) {
				assertTrue(rows.next());
				assertEquals(502, rows.getInt(1));
			}
		}
	}

	@Test
	void runnerRebuildsDependentViews() throws Exception {
		try (var c = DriverManager.getConnection("jdbc:sqlite::memory:")) {
			var plan = MigrationModelPlan.of(
					List.of(new MigrationModel("base", "SELECT 1 AS id", Materialization.VIEW),
							new MigrationModel("child", "SELECT id FROM /*$ref*/base", Materialization.VIEW)),
					List.of());
			assertTrue(MigrationModelRunner.run(c, plan).isSuccess());
			assertTrue(MigrationModelRunner.run(c, plan).isSuccess());
		}
	}

	@Test
	void failedModelRollsBackEarlierDdlAndRowsAndSkipsLaterModels() throws Exception {
		try (var c = DriverManager.getConnection("jdbc:sqlite::memory:")) {
			var plan = MigrationModelPlan
					.of(List.of(new MigrationModel("first", "SELECT 1 AS id", Materialization.TABLE),
							new MigrationModel("bad", "SELECT * FROM missing", Materialization.VIEW),
							new MigrationModel("last", "SELECT 3 AS id", Materialization.VIEW)), List.of());
			var result = MigrationModelRunner.run(c, plan);
			assertFalse(result.isSuccess());
			assertTrue(result.transactional());
			assertFalse(result.hasPublishedModels());
			assertEquals(
					List.of(MigrationModelRunner.Status.ROLLED_BACK, MigrationModelRunner.Status.FAILED,
							MigrationModelRunner.Status.SKIPPED),
					result.models().stream().map(m -> m.status()).toList());
			assertTrue(c.getAutoCommit());
			try (var s = c.createStatement();
					var rows = s.executeQuery(
							"SELECT count(*) FROM sqlite_schema WHERE name IN ('first','_sqlapp_transform_state')")) {
				assertTrue(rows.next());
				assertEquals(0, rows.getInt(1));
			}
		}
	}

	@Test
	void failedDataTestRollsBackPublishedView() throws Exception {
		try (var c = DriverManager.getConnection("jdbc:sqlite::memory:")) {
			var plan = MigrationModelPlan
					.of(List.of(new MigrationModel("output", "SELECT 1 AS id", Materialization.VIEW)), List.of());
			var test = new MigrationModelDataTest("positive", "output", MigrationModelDataTest.Kind.EXPRESSION,
					List.of(), List.of(), null, List.of(), "id>1", null, null, null,
					MigrationModelDataTest.Severity.ERROR);
			var result = MigrationModelRunner.run(c, plan, plan.models(),
					new MigrationModelRunner.Options(false, List.of(test)));
			assertFalse(result.isSuccess());
			assertFalse(result.dataTests().isSuccess());
			assertFalse(result.hasPublishedModels());
			assertEquals(MigrationModelRunner.Status.ROLLED_BACK, result.models().getFirst().status());
		}
	}

	@Test
	void unsupportedViewParametersRejectSelectionBeforePublication() throws Exception {
		try (var c = DriverManager.getConnection("jdbc:sqlite::memory:")) {
			var plan = MigrationModelPlan.of(
					List.of(new MigrationModel("first", "SELECT 1 AS id", Materialization.VIEW), new MigrationModel(
							"param", null, "SELECT /*n*/2 AS id", Materialization.VIEW, java.util.Map.of("n", 1))),
					List.of());
			assertThrows(IllegalArgumentException.class, () -> MigrationModelRunner.run(c, plan));
			try (var s = c.createStatement();
					var rows = s.executeQuery("SELECT count(*) FROM sqlite_schema WHERE name='first'")) {
				assertTrue(rows.next());
				assertEquals(0, rows.getInt(1));
			}
		}
	}
}
