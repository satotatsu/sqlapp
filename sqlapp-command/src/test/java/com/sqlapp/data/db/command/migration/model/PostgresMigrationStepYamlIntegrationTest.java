/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport;
import com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.util.JsonConverter;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Opt-in PostgreSQL integration of YAML tree steps through the command and the
 * pipeline. Creates only a uniquely named test schema.
 */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_POSTGRES_MODELS_URL", matches = ".+")
class PostgresMigrationStepYamlIntegrationTest {
	@TempDir
	Path directory;
	HikariDataSource database;
	String schema;
	List<java.io.File> classpath;

	@BeforeEach
	void connect() throws Exception {
		database = new HikariDataSource();
		database.setJdbcUrl(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_URL"));
		database.setUsername(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_USER"));
		database.setPassword(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_PASSWORD"));
		database.setMaximumPoolSize(3);
		schema = "yaml_" + UUID.randomUUID().toString().replace("-", "");
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + schema + ".raw(id integer primary key, value integer)");
		sql("INSERT INTO " + schema + ".raw VALUES (1,10),(2,20)");
		sql("CREATE TABLE " + schema + ".orders(id integer primary key, total integer)");
		sql("CREATE TABLE " + schema + ".order_lines(order_id integer references " + schema
				+ ".orders(id), line integer, amount integer, primary key(order_id, line))");
		classpath = StepClassCompiler.classpath(StepClassCompiler.compile(directory.resolve("work"), "example",
				"Explode", StepClassCompiler.explode("example", "Explode", "sqlapp.test.pg.yaml")));
	}

	@AfterEach
	void close() throws Exception {
		if (database != null) {
			try {
				sql("DROP SCHEMA " + schema + " CASCADE");
			} finally {
				database.close();
			}
		}
	}

	void sql(String sql) throws Exception {
		try (var connection = database.getConnection(); var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	Object scalar(String sql) throws Exception {
		try (var connection = database.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getObject(1);
		}
	}

	String yaml(String version, String orderTest) {
		return """
				sources:
				  - name: raw
				    table: %1$s.raw
				  - name: lines
				    table: %1$s.order_lines
				steps:
				  - name: explode
				    class: example.Explode
				    version: "%2$s"
				    reads: [input]
				    writes: [%1$s.orders, %1$s.order_lines]
				    replacement: replace
				    parameters: {factor: 2}
				    dataTests:
				      - table: %1$s.order_lines
				        relationships: {column: order_id, to: %1$s.orders, field: id}
				      - table: %1$s.orders
				        %3$s
				models:
				  - name: input
				    schema: %1$s
				    query: SELECT id, value FROM /*$source('raw')*/x
				  - name: summary
				    schema: %1$s
				    materialized: table
				    query: SELECT sum(amount) AS amount FROM /*$source('lines')*/x
				""".formatted(schema, version, orderTest);
	}

	ExecuteMigrationModelsCommand command(String yaml) throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml);
		var command = new ExecuteMigrationModelsCommand();
		command.setConfigurationFile(directory.resolve("models.yaml").toFile());
		command.setDataSource(database);
		command.setCloseDataSource(false);
		command.setStepClasspath(classpath);
		command.setStateFile(directory.resolve("state.json").toFile());
		return command;
	}

	@Test
	void commandBuildsStepsWithModelsTestsAndState() throws Exception {
		for (int run = 0; run < 2; run++) {
			var command = command(yaml("1", "rowCount: {min: 2}"));
			command.run();
			assertTrue(command.getResult().isSuccess());
			var step = command.getResult().models().get(1);
			assertTrue(step.isTreeStep());
			assertNotNull(step.tree());
			assertEquals(2L, scalar("SELECT count(*) FROM " + schema + ".orders"));
			assertEquals(4L, scalar("SELECT count(*) FROM " + schema + ".order_lines"));
			assertEquals("120", scalar("SELECT amount FROM " + schema + ".summary").toString());
			assertEquals(2, command.getDataTestResults().tests().size());
		}
		// Nothing changed: modifiedOnly builds nothing.
		var unchanged = command(yaml("1", "rowCount: {min: 2}"));
		unchanged.setModifiedOnly(true);
		unchanged.run();
		assertEquals(List.of(), unchanged.getResult().models());
		// A new version rebuilds the step and its downstream model, not its input.
		sql("UPDATE " + schema + ".raw SET value = value + 1");
		var bumped = command(yaml("2", "rowCount: {min: 2}"));
		bumped.setModifiedOnly(true);
		bumped.run();
		assertEquals(List.of("explode", "summary"),
				bumped.getResult().models().stream().map(MigrationModelRunner.ModelResult::name).toList());
		assertEquals("128", scalar("SELECT amount FROM " + schema + ".summary").toString());
	}

	@Test
	void aFailingStepDataTestRollsBackTheRunUnlessDataTestsAreOff() throws Exception {
		command(yaml("1", "rowCount: {min: 2}")).run();
		sql("UPDATE " + schema + ".raw SET value = value + 1");
		var failing = command(yaml("1", "rowCount: {max: 1}"));
		assertThrows(CommandException.class, failing::run);
		assertEquals(MigrationModelRunner.Status.ROLLED_BACK, failing.getResult().models().get(1).status());
		assertNotNull(failing.getResult().models().get(1).tree());
		assertEquals("40", scalar("SELECT total FROM " + schema + ".orders WHERE id = 1").toString());
		assertEquals("120", scalar("SELECT amount FROM " + schema + ".summary").toString());

		var off = command(yaml("1", "rowCount: {max: 1}"));
		off.setDataTestsEnabled(false);
		off.run();
		assertEquals("44", scalar("SELECT total FROM " + schema + ".orders WHERE id = 1").toString());

		sql("DELETE FROM " + schema + ".order_lines");
		sql("DELETE FROM " + schema + ".orders");
		var testOnly = command(yaml("1", "rowCount: {max: 1}"));
		testOnly.setTestOnly(true);
		testOnly.run();
		assertNull(testOnly.getResult());
		assertEquals(0L, scalar("SELECT count(*) FROM " + schema + ".orders"));
	}

	@Test
	void pipelineBuildsAndPublishesStepTables() throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml("1", "rowCount: {min: 2}"));
		Files.writeString(directory.resolve("publish.yaml"), """
				formatVersion: 1
				source: work
				target: dst
				sourceSchema: %s
				tables: [orders, order_lines, summary]
				schemaMode: CREATE_MISSING
				targetPreparation: STAGED_REPLACE
				""".formatted(schema));
		Files.writeString(directory.resolve("pipeline.yaml"), """
				formatVersion: 1
				models: models.yaml
				publish: publish.yaml
				""");
		var target = new JDBCDataSource();
		target.setUrl("jdbc:hsqldb:mem:steps_" + UUID.randomUUID());
		target.setUser("SA");
		target.setPassword("");
		var review = pipeline(target, null);
		String fingerprint = review.validateInputs().fingerprint();
		// Without the class path the definitions cannot be read.
		var missing = pipeline(target, null);
		missing.setStepClasspath(List.of());
		assertThrows(RuntimeException.class, missing::validateInputs);
		var run = pipeline(target, fingerprint);
		run.run();
		var report = new JsonConverter().fromJsonString(Files.readString(run.getReportFile()),
				MigrationPipelineReport.class);
		assertEquals(MigrationPipelineReport.Status.SUCCEEDED, report.status());
		try (var c = target.getConnection();
				var st = c.createStatement();
				var rows = st.executeQuery("SELECT count(*) FROM \"order_lines\"")) {
			rows.next();
			assertEquals(4, rows.getInt(1));
		}
		// A changed class path changes the approved fingerprint.
		Files.writeString(directory.resolve("work/classes/changed.txt"), "x");
		assertNotEquals(fingerprint, pipeline(target, null).validateInputs().fingerprint());
	}

	RunMigrationPipelineCommand pipeline(javax.sql.DataSource target, String fingerprint) {
		var command = new RunMigrationPipelineCommand();
		command.setConfigurationFile(directory.resolve("pipeline.yaml").toFile());
		command.setWorkspaceDirectory(directory.resolve("runs").toFile());
		command.setDataSource(database);
		command.setTargetDataSource(target);
		command.setCloseDataSource(false);
		command.setAllowExecution(fingerprint != null);
		command.setExpectedConfigurationFingerprint(fingerprint);
		command.setStepClasspath(classpath);
		return command;
	}
}
