/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.data.db.command.migration.pipeline.*;
import com.sqlapp.util.JsonConverter;
import com.zaxxer.hikari.HikariDataSource;
import org.hsqldb.jdbc.JDBCDataSource;

/** Opt-in PostgreSQL integration. Creates only a uniquely named test schema. */
@EnabledIfEnvironmentVariable(named="SQLAPP_TEST_POSTGRES_MODELS_URL", matches=".+")
class PostgresMigrationModelsIntegrationTest {
	@TempDir Path directory;
	HikariDataSource database;
	String schema;
	@BeforeEach void connect() throws Exception {
		database = new HikariDataSource();
		database.setJdbcUrl(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_URL"));
		database.setUsername(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_USER"));
		database.setPassword(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_PASSWORD"));
		database.setMaximumPoolSize(2);
		schema = "model_" + UUID.randomUUID().toString().replace("-", "");
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + schema + ".raw(id integer primary key, value integer)");
		sql("INSERT INTO " + schema + ".raw VALUES (1,10)");
	}
	@AfterEach void close() throws Exception {
		if (database != null) {
			try {
				sql("DROP TABLE IF EXISTS " + schema + ".fact RESTRICT");
				sql("DROP TABLE IF EXISTS " + schema + ".raw RESTRICT");
				sql("DROP SCHEMA " + schema + " RESTRICT");
			} finally { database.close(); }
		}
	}
	void sql(String sql) throws Exception { try (var connection=database.getConnection(); var statement=connection.createStatement()) { statement.execute(sql); } }
	Object scalar(String sql) throws Exception { try (var connection=database.getConnection(); var statement=connection.createStatement(); var rows=statement.executeQuery(sql)) { rows.next(); return rows.getObject(1); } }
	String yaml(String expression, int minimum) {
		return """
            sources:
              - name: raw
                table: %s.raw
            models:
              - name: fact
                schema: %s
                materialized: incremental
                columns:
                  - {name: id, type: INT}
                  - {name: value, type: INT, notNull: true}
                primaryKey: [id]
                query: SELECT id, %s AS value FROM /*$source('raw')*/raw
                dataTests:
                  - rowCount: {min: %d}
            unitTests:
              - name: transforms
                model: fact
                given:
                  raw:
                    columns: [id, value]
                    rows: [[1, 10]]
                expect:
                  rows: [[1, 10]]
            """.formatted(schema, schema, expression, minimum);
	}
	ExecuteMigrationModelsCommand command(String yaml) throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml);
		var command = new ExecuteMigrationModelsCommand();
		command.setConfigurationFile(directory.resolve("models.yaml").toFile());
		command.setDataSource(database);
		command.setCloseDataSource(false);
		return command;
	}
	@Test void commandBuildsTestsAndRollsBackRowsAndFingerprint() throws Exception {
		var first = command(yaml("value",1)); first.run();
		assertTrue(first.getResult().isSuccess());
		String comment = (String) scalar("SELECT obj_description('" + schema + ".fact'::regclass,'pg_class')");
		sql("UPDATE " + schema + ".raw SET value=20");
		String twoModels = yaml("value",1).replace("unitTests:", "  - name: broken\n    schema: " + schema
				+ "\n    materialized: table\n    query: SELECT 1/0 AS id\nunitTests:");
		var modelFailure = command(twoModels); modelFailure.setUnitTestsEnabled(false);
		assertThrows(CommandException.class, modelFailure::run);
		assertEquals(MigrationModelRunner.Status.ROLLED_BACK, modelFailure.getResult().models().getFirst().status());
		assertEquals(10, scalar("SELECT value FROM " + schema + ".fact"));

		var failed = command(yaml("value",2));
		assertThrows(CommandException.class, failed::run);
		assertEquals(10, scalar("SELECT value FROM " + schema + ".fact"));
		assertEquals(comment, scalar("SELECT obj_description('" + schema + ".fact'::regclass,'pg_class')"));
		var changed = command(yaml("value + 0",1)); changed.setUnitTestsEnabled(false);
		assertThrows(CommandException.class, changed::run);
		var broken = command(yaml("1 / (value-value)",1)); broken.setUnitTestsEnabled(false); broken.setFullRefresh(true);
		assertThrows(CommandException.class, broken::run);
		assertEquals(10, scalar("SELECT value FROM " + schema + ".fact"));
		var refresh = command(yaml("value + 0",1)); refresh.setUnitTestsEnabled(false); refresh.setFullRefresh(true); refresh.run();
		assertEquals(20, scalar("SELECT value FROM " + schema + ".fact"));
	}
	@Test void pipelinePublishesAndResumesUsingExistingReports() throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml("value",1));
		Files.writeString(directory.resolve("publish.yaml"), """
            formatVersion: 1
            source: work
            target: dst
            sourceSchema: %s
            tables: [fact]
            schemaMode: CREATE_MISSING
            targetPreparation: STAGED_REPLACE
            """.formatted(schema));
		Files.writeString(directory.resolve("pipeline.yaml"), """
            formatVersion: 1
            models: models.yaml
            publish: publish.yaml
            """);
		Files.writeString(directory.resolve("load.yaml"), """
            formatVersion: 1
            source: src
            target: work
            sourceSchema: PUBLIC
            targetSchema: %s
            tables: [raw]
            schemaMode: REQUIRE_EXISTING
            targetPreparation: STAGED_REPLACE
            """.formatted(schema));
		Files.writeString(directory.resolve("pipeline.yaml"), Files.readString(directory.resolve("pipeline.yaml")).replace("models:", "load: load.yaml\nmodels:"));
		var source = new JDBCDataSource();
		source.setUrl("jdbc:hsqldb:mem:pgsource_" + UUID.randomUUID()); source.setUser("SA"); source.setPassword("");
		try (var c = source.getConnection(); var st = c.createStatement()) {
			st.execute("CREATE TABLE \"raw\" (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" INTEGER)");
			st.execute("INSERT INTO \"raw\" VALUES (1,10)");
		}
		var target = new JDBCDataSource();
		target.setUrl("jdbc:hsqldb:mem:pgmodels_" + UUID.randomUUID()); target.setUser("SA"); target.setPassword("");
		var review = pipeline(target, null); review.setSourceDataSource(source);
		String fingerprint = review.validateInputs().fingerprint();
		var run = pipeline(target, fingerprint); run.setSourceDataSource(source); run.run();
		var report = new JsonConverter().fromJsonString(Files.readString(run.getReportFile()), MigrationPipelineReport.class);
		assertEquals(MigrationPipelineReport.Status.SUCCEEDED, report.status());
		assertNotNull(report.engineIdentity());
		assertEquals(MigrationPipelineReport.Status.SUCCEEDED, report.step(MigrationPipelineReport.Step.LOAD).status());
		var completed = pipeline(target, fingerprint);
		completed.setSourceDataSource(source);
		completed.setResumeRun(report.runId());
		assertThrows(IllegalArgumentException.class, completed::run);
		try (var c = target.getConnection(); var st = c.createStatement()) {
			st.execute("DELETE FROM \"fact\"");
			st.execute("ALTER TABLE \"fact\" ADD CONSTRAINT reject_publish CHECK (\"value\" < 0)");
		}
		var failed = pipeline(target, fingerprint); failed.setSourceDataSource(source);
		assertThrows(CommandException.class, failed::run);
		var failedReport = new JsonConverter().fromJsonString(Files.readString(failed.getReportFile()), MigrationPipelineReport.class);
		assertEquals(MigrationPipelineReport.Status.FAILED, failedReport.step(MigrationPipelineReport.Step.PUBLISH).status());
		assertEquals(MigrationPipelineReport.Status.SUCCEEDED, failedReport.step(MigrationPipelineReport.Step.MODELS).status());
		try (var c = target.getConnection(); var st = c.createStatement()) {
			st.execute("ALTER TABLE \"fact\" DROP CONSTRAINT reject_publish");
		}
		var resume = pipeline(target, fingerprint); resume.setSourceDataSource(source); resume.setResumeRun(failedReport.runId()); resume.run();
		var resumed = new JsonConverter().fromJsonString(Files.readString(resume.getReportFile()), MigrationPipelineReport.class);
		assertEquals(MigrationPipelineReport.Status.SUCCEEDED, resumed.status());
		assertEquals(failedReport.runId(), resumed.step(MigrationPipelineReport.Step.MODELS).carriedFrom());
		assertEquals(report.engineIdentity(), resumed.engineIdentity());
		try (var c = target.getConnection(); var st = c.createStatement(); var rows = st.executeQuery("SELECT \"value\" FROM \"fact\"")) {
			assertTrue(rows.next()); assertEquals(10, rows.getInt(1)); assertFalse(rows.next());
		}
	}
	RunMigrationPipelineCommand pipeline(javax.sql.DataSource target, String fingerprint) {
		var command = new RunMigrationPipelineCommand();
		command.setConfigurationFile(directory.resolve("pipeline.yaml").toFile());
		command.setWorkspaceDirectory(directory.resolve("runs").toFile());
		command.setDataSource(database); command.setTargetDataSource(target); command.setCloseDataSource(false);
		command.setAllowExecution(fingerprint != null); command.setExpectedConfigurationFingerprint(fingerprint);
		return command;
	}
}
