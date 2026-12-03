/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.Status;
import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.Step;
import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.StepReport;
import com.sqlapp.data.db.command.migration.transfer.TransferNameMappingIO;
import com.sqlapp.util.JsonConverter;
import com.zaxxer.hikari.HikariDataSource;

/** HSQLDB source, DuckDB engine and HSQLDB target, all embedded. */
class RunMigrationPipelineCommandTest {
	private static final String MODELS = """
			sources:
			  - name: customer
			    table: CUSTOMER
			  - name: orders
			    table: ORDERS
			models:
			  - name: CUSTOMER_SALES
			    materialized: table
			    columns:
			      - {name: CUSTOMER_ID, type: INT}
			      - {name: NAME, type: VARCHAR(50), notNull: true}
			      - {name: TOTAL, type: "DECIMAL(12,2)"}
			    primaryKey: [CUSTOMER_ID]
			    query: |
			      SELECT c.ID AS CUSTOMER_ID, c.NAME, AMOUNT_EXPRESSION AS TOTAL
			      FROM /*$source('customer')*/customer c
			      JOIN /*$source('orders')*/orders o ON o.CUSTOMER_ID = c.ID
			      GROUP BY c.ID, c.NAME
			    dataTests:
			      - expression: TOTAL > 0
			      - rowCount: {min: MIN_ROWS}
			unitTests:
			  - name: sums-orders
			    model: CUSTOMER_SALES
			    given:
			      customer:
			        columns: [ID, NAME]
			        rows:
			          - [1, ALICE]
			      orders:
			        sql: SELECT 1 AS CUSTOMER_ID, CAST(1.50 AS DECIMAL(10,2)) AS AMOUNT
			    expect:
			      rows:
			        - [1, ALICE, 'EXPECTED']
			""";

	@TempDir
	Path directory;

	private JDBCDataSource source;
	private HikariDataSource engine;
	private JDBCDataSource target;

	@BeforeEach
	void databases() throws Exception {
		source = hsql();
		target = hsql();
		engine = new HikariDataSource();
		engine.setJdbcUrl("jdbc:duckdb:" + directory.resolve("work.duckdb").toString().replace('\\', '/'));
		engine.setMaximumPoolSize(2);
		execute(source, "CREATE TABLE CUSTOMER(ID INTEGER NOT NULL PRIMARY KEY, NAME VARCHAR(50) NOT NULL)",
				"CREATE TABLE ORDERS(ID INTEGER NOT NULL PRIMARY KEY,"
						+ " CUSTOMER_ID INTEGER NOT NULL REFERENCES CUSTOMER(ID), AMOUNT DECIMAL(10,2))",
				"INSERT INTO CUSTOMER VALUES (1, 'alice'), (2, 'bob')",
				"INSERT INTO ORDERS VALUES (10, 1, 150.25), (11, 1, 49.75), (12, 2, 120.00)");
		write("load.yaml", """
				formatVersion: 1
				source: src
				target: work
				tables: [CUSTOMER, ORDERS]
				schemaMode: CREATE_MISSING
				""");
		write("publish.yaml", """
				formatVersion: 1
				source: work
				target: dst
				tables: [CUSTOMER_SALES]
				schemaMode: CREATE_MISSING
				""");
		models("CAST(sum(o.AMOUNT) AS DECIMAL(12,2))");
		write("pipeline.yaml", """
				formatVersion: 1
				load: load.yaml
				models: models.yaml
				publish: publish.yaml
				""");
	}

	@AfterEach
	void close() throws Exception {
		engine.close();
		execute(source, "SHUTDOWN");
		execute(target, "SHUTDOWN");
	}

	@Test
	void qualifiedModelsRetainDeclaredTypesWhenPublishUsesShortTableNames() throws Exception {
		Path models = directory.resolve("models.yaml");
		Files.writeString(models,
				Files.readString(models).replace("- name: CUSTOMER_SALES", "- name: CUSTOMER_SALES\n    schema: main"));
		Path publish = directory.resolve("publish.yaml");
		Files.writeString(publish, Files.readString(publish) + "sourceSchema: main\n");
		var command = command(null);
		command.run();
		command = command(command.getConfigurationFingerprint());
		command.run();
		assertEquals(Status.SUCCEEDED, report(command).status());
		assertEquals(List.of("1 | alice | 200.00", "2 | bob | 120.00"),
				rows(target, "SELECT * FROM CUSTOMER_SALES ORDER BY CUSTOMER_ID"));
		assertEquals(List.of("VARCHAR | 50"), rows(target,
				"SELECT TYPE_NAME,COLUMN_SIZE FROM INFORMATION_SCHEMA.SYSTEM_COLUMNS WHERE TABLE_NAME='CUSTOMER_SALES' AND COLUMN_NAME='NAME'"));
	}

	@Test
	void runsLoadModelsAndPublishAfterApproval() throws Exception {
		final RunMigrationPipelineCommand review = command(null);
		review.run();
		assertTrue(review.getConfigurationFingerprint().matches("sha256:[0-9a-f]{64}"));
		assertNull(review.getRunDirectory());
		assertEquals(List.of(), Files.list(directory.resolve("runs")).toList(), "review creates no run");

		final RunMigrationPipelineCommand command = command(review.getConfigurationFingerprint());
		command.run();
		final MigrationPipelineReport report = report(command);
		assertEquals(Status.SUCCEEDED, report.status());
		for (final Step step : Step.values()) {
			assertEquals(Status.SUCCEEDED, report.step(step).status(), step.name());
		}
		assertEquals("unit tests passed: 1, models built: 1", report.step(Step.MODELS).detail());
		assertEquals("passed: 2, warned: 0, failed: 0", report.step(Step.DATA_TESTS).detail());
		assertEquals("phase: COMPLETE, verified: true", report.step(Step.PUBLISH).detail());
		assertTrue(Files.isRegularFile(Path.of(report.step(Step.PUBLISH).resultFile())));
		assertEquals(List.of("1 | alice | 200.00", "2 | bob | 120.00"),
				rows(target, "SELECT * FROM CUSTOMER_SALES ORDER BY CUSTOMER_ID"));
		assertEquals(List.of("NAME | VARCHAR | 50 | NO"),
				rows(target, "SELECT COLUMN_NAME, TYPE_NAME, COLUMN_SIZE,"
						+ " IS_NULLABLE FROM INFORMATION_SCHEMA.SYSTEM_COLUMNS WHERE TABLE_NAME = 'CUSTOMER_SALES'"
						+ " AND COLUMN_NAME = 'NAME'"));
		// The run's declared columns were the contract of the publish transfer.
		final var mapping = new TransferNameMappingIO()
				.read(command.getRunDirectory().resolve("publish-job/model-types.yaml"));
		assertTrue(mapping.configuration().tables().get("CUSTOMER_SALES").declaresContract());
	}

	@Test
	void failedModelStopsBeforePublishing() throws Exception {
		// The unit test passes; the declared DECIMAL(12,2) would round 200 / 7.
		models("CAST(sum(o.AMOUNT) / 7 AS DECIMAL(18,4))", "0.2143");
		final RunMigrationPipelineCommand command = command(fingerprint());
		final RuntimeException e = assertThrows(RuntimeException.class, command::run);
		assertTrue(e.getMessage().contains("stopped at MODELS"), e.getMessage());
		final MigrationPipelineReport report = report(command);
		assertEquals(Status.FAILED, report.status());
		assertEquals(Status.SUCCEEDED, report.step(Step.LOAD).status());
		assertEquals(Status.FAILED, report.step(Step.MODELS).status());
		assertTrue(report.step(Step.MODELS).message().contains("TOTAL"), report.step(Step.MODELS).message());
		assertEquals(Status.NOT_RUN, report.step(Step.PUBLISH).status());
		assertEquals(List.of("0"), rows(target,
				"SELECT count(*) FROM INFORMATION_SCHEMA.TABLES" + " WHERE TABLE_NAME = 'CUSTOMER_SALES'"));
	}

	@Test
	void failedDataTestStopsBeforePublishing() throws Exception {
		write("models.yaml", Files.readString(directory.resolve("models.yaml")).replace("{min: 1}", "{min: 3}"));
		final RunMigrationPipelineCommand command = command(fingerprint());
		final RuntimeException e = assertThrows(RuntimeException.class, command::run);
		assertTrue(e.getMessage().contains("stopped at DATA_TESTS"), e.getMessage());
		final MigrationPipelineReport report = report(command);
		// Models and tests share one transaction: the models were rolled back.
		assertEquals(Status.FAILED, report.step(Step.MODELS).status());
		assertEquals("Rolled back: data tests failed.", report.step(Step.MODELS).message());
		assertEquals(0L,
				Long.parseLong(rows(engine,
						"SELECT count(*) FROM information_schema.tables" + " WHERE table_name = 'CUSTOMER_SALES'")
						.getFirst()));
		assertEquals(Status.FAILED, report.step(Step.DATA_TESTS).status());
		assertTrue(report.step(Step.DATA_TESTS).message().contains("CUSTOMER_SALES.row_count: row count 2"),
				report.step(Step.DATA_TESTS).message());
		assertEquals(Status.NOT_RUN, report.step(Step.PUBLISH).status());
		assertEquals(List.of("0"), rows(target,
				"SELECT count(*) FROM INFORMATION_SCHEMA.TABLES" + " WHERE TABLE_NAME = 'CUSTOMER_SALES'"));
	}

	@Test
	void theReportCarriesNoValuesFromAFailedTestQuery() throws Exception {
		// DuckDB quotes 'alice' in the message of the failed cast.
		write("models.yaml", Files.readString(directory.resolve("models.yaml")).replace("      - expression: TOTAL > 0",
				"      - sql: SELECT * FROM /*$ref('CUSTOMER_SALES')*/CUSTOMER_SALES WHERE CAST(NAME AS INTEGER) > 0"));
		final RunMigrationPipelineCommand command = command(fingerprint());
		final RuntimeException e = assertThrows(RuntimeException.class, command::run);
		final MigrationPipelineReport report = report(command);
		assertEquals(Status.FAILED, report.step(Step.DATA_TESTS).status());
		assertTrue(report.step(Step.DATA_TESTS).message().contains("test query failed"),
				report.step(Step.DATA_TESTS).message());
		assertFalse(Files.readString(command.getReportFile()).contains("alice"));
		assertFalse(e.getMessage().contains("alice"), e.getMessage());
	}

	@Test
	void failedPublishKeepsTheTransferReports() throws Exception {
		execute(target,
				"CREATE TABLE CUSTOMER_SALES(CUSTOMER_ID INTEGER NOT NULL PRIMARY KEY,"
						+ " NAME VARCHAR(50) NOT NULL, TOTAL DECIMAL(12,2))",
				"INSERT INTO CUSTOMER_SALES VALUES (9, 'x', 1)");
		final RunMigrationPipelineCommand command = command(fingerprint());
		assertThrows(RuntimeException.class, command::run);
		final MigrationPipelineReport report = report(command);
		assertEquals(Status.SUCCEEDED, report.step(Step.MODELS).status());
		assertEquals(Status.FAILED, report.step(Step.PUBLISH).status());
		assertTrue(report.step(Step.PUBLISH).message().contains("empty"), report.step(Step.PUBLISH).message());
		assertEquals(List.of("9 | x | 1.00"), rows(target, "SELECT * FROM CUSTOMER_SALES"));
	}

	@Test
	void changedDefinitionsNeedANewApproval() throws Exception {
		final String approved = fingerprint();
		models("CAST(sum(o.AMOUNT) AS DECIMAL(12,2)) + 0");
		final RunMigrationPipelineCommand command = command(approved);
		final var e = assertThrows(IllegalArgumentException.class, command::run);
		assertTrue(e.getMessage().contains("changed"), e.getMessage());
		assertNull(command.getRunDirectory());
	}

	@Test
	void rejectsJobsThatTheRunCannotVouchFor() throws Exception {
		write("publish.yaml", Files.readString(directory.resolve("publish.yaml")) + "mappingFile: other.yaml\n");
		var e = assertThrows(IllegalArgumentException.class, command(null)::validateInputs);
		assertTrue(e.getMessage().contains("mappingFile"), e.getMessage());
		write("publish.yaml", """
				formatVersion: 1
				source: work
				target: dst
				tables: [CUSTOMER_SALES]
				schemaMode: CREATE_MISSING
				verify: false
				""");
		e = assertThrows(IllegalArgumentException.class, command(null)::validateInputs);
		assertTrue(e.getMessage().contains("verify"), e.getMessage());
	}

	@Test
	void reloadsAPersistentEngineWithStagedReplacement() throws Exception {
		stagedReplacement("createForeignKeys: false\n");
		command(fingerprint()).run();
		assertEquals(List.of("0"),
				rows(engine, "SELECT count(*) FROM duckdb_constraints() WHERE constraint_type = 'FOREIGN KEY'"));
		execute(source, "DELETE FROM ORDERS WHERE ID = 11", "UPDATE ORDERS SET AMOUNT = 80 WHERE ID = 12",
				"INSERT INTO CUSTOMER VALUES (3, 'carol')", "INSERT INTO ORDERS VALUES (13, 3, 5.00)");
		final RunMigrationPipelineCommand second = command(fingerprint());
		second.run();
		assertEquals(Status.SUCCEEDED, report(second).status());
		// The deleted order left the engine with the rest of the old rows.
		assertEquals(List.of("10 | 1 | 150.25", "12 | 2 | 80.00", "13 | 3 | 5.00"),
				rows(engine, "SELECT * FROM ORDERS ORDER BY ID"));
		assertEquals(List.of("1 | alice | 150.25", "2 | bob | 80.00", "3 | carol | 5.00"),
				rows(target, "SELECT * FROM CUSTOMER_SALES ORDER BY CUSTOMER_ID"));
	}

	@Test
	void stagedReplacementRefusesForeignKeysInTheEngine() throws Exception {
		stagedReplacement("");
		// CREATE_MISSING would copy the foreign key of ORDERS into the engine.
		final RunMigrationPipelineCommand created = command(fingerprint());
		assertThrows(RuntimeException.class, created::run);
		StepReport load = report(created).step(Step.LOAD);
		assertEquals(Status.FAILED, load.status());
		assertTrue(load.message().contains("createForeignKeys: false"), load.message());

		execute(engine, "CREATE TABLE CUSTOMER(ID INTEGER NOT NULL PRIMARY KEY, NAME VARCHAR(50) NOT NULL)",
				"CREATE TABLE ORDERS(ID INTEGER NOT NULL PRIMARY KEY,"
						+ " CUSTOMER_ID INTEGER NOT NULL REFERENCES CUSTOMER(ID), AMOUNT DECIMAL(10,2))");
		final RunMigrationPipelineCommand existing = command(fingerprint());
		assertThrows(RuntimeException.class, existing::run);
		load = report(existing).step(Step.LOAD);
		assertTrue(load.message().contains("foreign key of main.ORDERS references it"), load.message());
	}

	@Test
	void loadsOnlyTheWindowAboveTheCursorOfTheEngine() throws Exception {
		execute(source,
				"ALTER TABLE ORDERS ADD COLUMN UPDATED_AT TIMESTAMP DEFAULT TIMESTAMP '2026-01-01 00:00:00'"
						+ " NOT NULL",
				"UPDATE ORDERS SET UPDATED_AT = TIMESTAMP '2026-01-02 00:00:00' WHERE ID = 11",
				"UPDATE ORDERS SET UPDATED_AT = TIMESTAMP '2026-01-03 00:00:00' WHERE ID = 12");
		incremental("lookback: PT1H");
		command(fingerprint()).run();
		assertEquals(List.of("10", "11", "12"), rows(engine, "SELECT ID FROM ORDERS ORDER BY ID"));

		execute(source,
				// In the window: copied again.
				"UPDATE ORDERS SET AMOUNT = 80, UPDATED_AT = TIMESTAMP '2026-01-04 00:00:00' WHERE ID = 12",
				"INSERT INTO ORDERS VALUES (13, 2, 5.00, TIMESTAMP '2026-01-05 00:00:00')",
				// Below the window: an update without a newer cursor, and a delete, stay
				// unseen.
				"UPDATE ORDERS SET AMOUNT = 1 WHERE ID = 10", "DELETE FROM ORDERS WHERE ID = 11",
				// CUSTOMER has no cursor: the whole table is the window.
				"INSERT INTO CUSTOMER VALUES (3, 'carol')");
		final RunMigrationPipelineCommand second = command(fingerprint());
		second.run();
		assertEquals(Status.SUCCEEDED, report(second).status());
		assertEquals(List.of("10 | 150.25", "11 | 49.75", "12 | 80.00", "13 | 5.00"),
				rows(engine, "SELECT ID, AMOUNT FROM ORDERS ORDER BY ID"));
		assertEquals(List.of("1", "2", "3"), rows(engine, "SELECT ID FROM CUSTOMER ORDER BY ID"));

		// A row deleted from the source inside the window leaves the engine too.
		execute(source, "DELETE FROM ORDERS WHERE ID = 13");
		command(fingerprint()).run();
		assertEquals(List.of("10", "11", "12"), rows(engine, "SELECT ID FROM ORDERS ORDER BY ID"));
	}

	@Test
	void incrementalLoadReadsTheBoundUnderMappedNames() throws Exception {
		execute(source, "ALTER TABLE ORDERS ADD COLUMN UPDATED_AT TIMESTAMP DEFAULT TIMESTAMP '2026-01-01 00:00:00'"
				+ " NOT NULL", "UPDATE ORDERS SET UPDATED_AT = TIMESTAMP '2026-01-03 00:00:00' WHERE ID = 12");
		write("names.yaml", """
				formatVersion: 1
				tables:
				  CUSTOMER: {columns: {}}
				  ORDERS: {columns: {UPDATED_AT: CHANGED_AT}}
				""");
		incremental("lookback: PT1H");
		write("load.yaml", Files.readString(directory.resolve("load.yaml")) + "mappingFile: names.yaml\n");
		command(fingerprint()).run();
		assertEquals(List.of("12 | 2026-01-03 00:00:00"),
				rows(engine, "SELECT ID, CAST(CHANGED_AT AS VARCHAR) FROM ORDERS"
						+ " WHERE CHANGED_AT >= TIMESTAMP '2026-01-02 00:00:00'"));
		execute(source, "UPDATE ORDERS SET AMOUNT = 80, UPDATED_AT = TIMESTAMP '2026-01-04 00:00:00' WHERE ID = 12",
				"UPDATE ORDERS SET AMOUNT = 1 WHERE ID = 10");
		final RunMigrationPipelineCommand second = command(fingerprint());
		second.run();
		// The window starts below the largest CHANGED_AT: the update of 10 stays
		// unseen.
		assertEquals(List.of("10 | 150.25", "11 | 49.75", "12 | 80.00"),
				rows(engine, "SELECT ID, AMOUNT FROM ORDERS ORDER BY ID"));
		final String review = Files.readString(Path.of(report(second).step(Step.LOAD).reviewFile()));
		assertTrue(review.contains("rows with UPDATED_AT >= 2026-01-02T23:00:00"), review);
	}

	@Test
	void previewsTheLoadWindowsWithoutCopying() throws Exception {
		execute(source, "ALTER TABLE ORDERS ADD COLUMN UPDATED_AT TIMESTAMP DEFAULT TIMESTAMP '2026-01-01 00:00:00'"
				+ " NOT NULL", "UPDATE ORDERS SET UPDATED_AT = TIMESTAMP '2026-01-03 00:00:00' WHERE ID = 12");
		severalLoads();
		command(fingerprint()).run();
		execute(source, "UPDATE ORDERS SET AMOUNT = 1, UPDATED_AT = TIMESTAMP '2026-01-04 00:00:00' WHERE ID = 12");
		final long runs = Files.list(directory.resolve("runs")).count();

		final RunMigrationPipelineCommand preview = command(null);
		preview.setPreviewLoad(true);
		preview.run();
		final String lines = String.join("\n", preview.getLoadPreview());
		assertTrue(
				lines.contains(
						"load-incremental.yaml: INCREMENTAL ORDERS: rows with UPDATED_AT >= 2026-01-02T23:00:00"),
				lines);
		assertTrue(lines.contains("WARNING: ORDERS (load-incremental.yaml) references CUSTOMER"), lines);
		// Nothing was copied, and no run was recorded.
		assertEquals(List.of("12 | 120.00"), rows(engine, "SELECT ID, AMOUNT FROM ORDERS WHERE ID = 12"));
		assertEquals(runs + 1, Files.list(directory.resolve("runs")).count(), "only the previews directory");
	}

	@Test
	void aFailedIncrementalLoadLeavesTheEngineAsItWas() throws Exception {
		execute(source, "ALTER TABLE ORDERS ADD COLUMN UPDATED_AT TIMESTAMP DEFAULT TIMESTAMP '2026-01-01 00:00:00'"
				+ " NOT NULL", "UPDATE ORDERS SET UPDATED_AT = TIMESTAMP '2026-01-03 00:00:00' WHERE ID = 12");
		// The engine refuses amounts of 300 or more, which the stage does not know.
		execute(engine, "CREATE TABLE CUSTOMER(ID INTEGER NOT NULL PRIMARY KEY, NAME VARCHAR(50) NOT NULL)",
				"CREATE TABLE ORDERS(ID INTEGER NOT NULL PRIMARY KEY, CUSTOMER_ID INTEGER NOT NULL,"
						+ " AMOUNT DECIMAL(10,2) CHECK (AMOUNT < 300), UPDATED_AT TIMESTAMP NOT NULL)");
		incremental("lookback: PT1H");
		command(fingerprint()).run();
		execute(source, "UPDATE ORDERS SET AMOUNT = 400, UPDATED_AT = TIMESTAMP '2026-01-04 00:00:00' WHERE ID = 12",
				"INSERT INTO ORDERS VALUES (13, 2, 5.00, TIMESTAMP '2026-01-05 00:00:00')");
		final RunMigrationPipelineCommand failed = command(fingerprint());
		assertThrows(RuntimeException.class, failed::run);
		assertEquals(Status.FAILED, report(failed).step(Step.LOAD).status());
		// Nothing of the window was replaced: the next bound is the same.
		assertEquals(List.of("10 | 150.25", "11 | 49.75", "12 | 120.00"),
				rows(engine, "SELECT ID, AMOUNT FROM ORDERS ORDER BY ID"));

		execute(source, "UPDATE ORDERS SET AMOUNT = 80 WHERE ID = 12");
		final RunMigrationPipelineCommand retried = command(fingerprint());
		retried.run();
		assertTrue(report(retried).step(Step.LOAD).detail().contains("released staging of run"),
				report(retried).step(Step.LOAD).detail());
		assertEquals(List.of("10 | 150.25", "11 | 49.75", "12 | 80.00", "13 | 5.00"),
				rows(engine, "SELECT ID, AMOUNT FROM ORDERS ORDER BY ID"));
		assertEquals(List.of("0"),
				rows(engine, "SELECT count(*) FROM duckdb_tables() WHERE table_name LIKE 'SQLAPP_STG_%'"));
	}

	@Test
	void incrementalLoadRejectsAnUnusableCursor() throws Exception {
		execute(source, "ALTER TABLE ORDERS ADD COLUMN UPDATED_AT TIMESTAMP");
		incremental("");
		final RunMigrationPipelineCommand nullable = command(fingerprint());
		assertThrows(RuntimeException.class, nullable::run);
		assertTrue(report(nullable).step(Step.LOAD).message().contains("must be a NOT NULL source column"),
				report(nullable).step(Step.LOAD).message());
		// First run: the engine is empty, so the whole table is copied without a
		// filter.
		execute(source, "UPDATE ORDERS SET UPDATED_AT = TIMESTAMP '2026-01-01 00:00:00'");
		execute(engine, "DROP TABLE IF EXISTS ORDERS", "DROP TABLE IF EXISTS CUSTOMER");
		execute(source, "ALTER TABLE ORDERS ALTER COLUMN UPDATED_AT SET NOT NULL");
		incremental("lookback: 10");
		command(fingerprint()).run();
		final RunMigrationPipelineCommand mismatch = command(fingerprint());
		assertThrows(RuntimeException.class, mismatch::run);
		final StepReport load = report(mismatch).step(Step.LOAD);
		assertTrue(load.message().contains("ISO-8601 duration"), load.message());
	}

	@Test
	void runsSeveralLoadJobsAndResumesAfterTheOneThatFailed() throws Exception {
		execute(source, "ALTER TABLE ORDERS ADD COLUMN UPDATED_AT TIMESTAMP DEFAULT TIMESTAMP '2026-01-01 00:00:00'"
				+ " NOT NULL");
		// CUSTOMER refuses the name 'carol', which its stage does not know.
		execute(engine, "CREATE TABLE CUSTOMER(ID INTEGER NOT NULL PRIMARY KEY,"
				+ " NAME VARCHAR(50) NOT NULL CHECK (NAME <> 'carol'))");
		severalLoads();
		command(fingerprint()).run();
		execute(source, "INSERT INTO CUSTOMER VALUES (3, 'carol')",
				"INSERT INTO ORDERS VALUES (13, 2, 5.00, TIMESTAMP '2026-01-05 00:00:00')");
		final RunMigrationPipelineCommand failed = command(fingerprint());
		assertThrows(RuntimeException.class, failed::run);
		final StepReport load = report(failed).step(Step.LOAD);
		assertEquals(Status.FAILED, load.status());
		assertEquals(List.of(Status.SUCCEEDED, Status.FAILED),
				load.jobs().stream().map(MigrationPipelineReport.JobReport::status).toList());
		assertEquals("load-replace.yaml", load.jobs().get(1).file());
		assertTrue(load.message().contains("Load job load-replace.yaml failed"), load.message());
		// ORDERS references CUSTOMER across the jobs: warned, also when the step
		// failed.
		assertTrue(load.detail().contains("ORDERS (load-incremental.yaml) references CUSTOMER (load-replace.yaml)"),
				load.detail());
		assertEquals(List.of("10", "11", "12", "13"), rows(engine, "SELECT ID FROM ORDERS ORDER BY ID"));

		execute(source, "UPDATE CUSTOMER SET NAME = 'dave' WHERE ID = 3");
		final String failedRun = report(failed).runId();
		final RunMigrationPipelineCommand resumed = command(fingerprint());
		resumed.setResumeRun(failedRun);
		resumed.run();
		final StepReport again = report(resumed).step(Step.LOAD);
		assertEquals(Status.SUCCEEDED, again.status());
		assertNull(again.carriedFrom());
		assertEquals(failedRun, again.jobs().get(0).carriedFrom());
		assertNull(again.jobs().get(1).carriedFrom());
		assertTrue(again.jobs().get(1).detail().contains("released staging of run " + failedRun),
				again.jobs().get(1).detail());
		assertTrue(again.detail().startsWith("load jobs run: 1 of 2, released staging of run " + failedRun),
				again.detail());
		assertTrue(again.detail().contains("warnings: ORDERS (load-incremental.yaml) references CUSTOMER"),
				again.detail());
		assertEquals(List.of("1 | alice", "2 | bob", "3 | dave"), rows(engine, "SELECT * FROM CUSTOMER ORDER BY ID"));
	}

	@Test
	void aTableIsLoadedByOneLoadJobOnly() throws Exception {
		severalLoads();
		write("load-replace.yaml", Files.readString(directory.resolve("load-replace.yaml"))
				.replace("tables: [CUSTOMER]", "tables: [CUSTOMER, ORDERS]"));
		final RunMigrationPipelineCommand command = command(null);
		assertTrue(assertThrows(IllegalArgumentException.class, command::validateInputs).getMessage()
				.contains("Table ORDERS is loaded by more than one load job"));
		write("pipeline.yaml", Files.readString(directory.resolve("pipeline.yaml")).replaceAll("load: .*",
				"load: [load-replace.yaml, load-replace.yaml]"));
		assertThrows(IllegalArgumentException.class, command::validateInputs);
	}

	private void severalLoads() throws Exception {
		final String load = Files.readString(directory.resolve("load.yaml"));
		write("load-incremental.yaml",
				load.replace("tables: [CUSTOMER, ORDERS]", "tables: [ORDERS]")
						+ "targetPreparation: INCREMENTAL\ncreateForeignKeys: false\n"
						+ "incremental:\n  ORDERS: {cursor: UPDATED_AT, lookback: PT1H}\n");
		write("load-replace.yaml", load.replace("tables: [CUSTOMER, ORDERS]", "tables: [CUSTOMER]")
				+ "targetPreparation: STAGED_REPLACE\ncreateForeignKeys: false\n");
		write("pipeline.yaml", Files.readString(directory.resolve("pipeline.yaml")).replaceAll("load: .*",
				"load: [load-incremental.yaml, load-replace.yaml]"));
		write("publish.yaml",
				Files.readString(directory.resolve("publish.yaml")) + "targetPreparation: STAGED_REPLACE\n");
	}

	private void incremental(final String lookback) throws Exception {
		write("load.yaml", Files.readString(directory.resolve("load.yaml")).replaceAll("(?s)targetPreparation.*", "")
				+ "targetPreparation: INCREMENTAL\ncreateForeignKeys: false\nincremental:\n  ORDERS: {cursor: UPDATED_AT"
				+ (lookback.isEmpty() ? "" : ", " + lookback) + "}\n");
		write("publish.yaml",
				Files.readString(directory.resolve("publish.yaml")).replaceAll("(?s)targetPreparation.*", "")
						+ "targetPreparation: STAGED_REPLACE\n");
	}

	private void stagedReplacement(final String loadSettings) throws Exception {
		write("load.yaml", Files.readString(directory.resolve("load.yaml")) + "targetPreparation: STAGED_REPLACE\n"
				+ loadSettings);
		write("publish.yaml",
				Files.readString(directory.resolve("publish.yaml")) + "targetPreparation: STAGED_REPLACE\n");
	}

	@Test
	void resumesAFailedPublishWithoutLoadingOrBuildingAgain() throws Exception {
		execute(target,
				"CREATE TABLE CUSTOMER_SALES(CUSTOMER_ID INTEGER NOT NULL PRIMARY KEY,"
						+ " NAME VARCHAR(50) NOT NULL, TOTAL DECIMAL(12,2))",
				"INSERT INTO CUSTOMER_SALES VALUES (9, 'x', 1)");
		final RunMigrationPipelineCommand failed = command(fingerprint());
		assertThrows(RuntimeException.class, failed::run);
		final String failedRun = report(failed).runId();
		execute(target, "DELETE FROM CUSTOMER_SALES");
		// Neither change may reach the target: the load and the build are carried over.
		execute(source, "UPDATE ORDERS SET AMOUNT = 1");
		execute(engine, "UPDATE CUSTOMER_SALES SET TOTAL = 7 WHERE CUSTOMER_ID = 2");

		final RunMigrationPipelineCommand resumed = command(fingerprint());
		resumed.setResumeRun(failedRun);
		resumed.run();
		final MigrationPipelineReport report = report(resumed);
		assertEquals(Status.SUCCEEDED, report.status());
		assertEquals(failedRun, report.resumedFrom());
		for (final Step step : List.of(Step.LOAD, Step.MODELS, Step.DATA_TESTS)) {
			assertEquals(Status.SUCCEEDED, report.step(step).status(), step.name());
			assertEquals(failedRun, report.step(step).carriedFrom(), step.name());
		}
		assertEquals(Status.SUCCEEDED, report.step(Step.PUBLISH).status());
		assertNull(report.step(Step.PUBLISH).carriedFrom());
		assertEquals(List.of("1 | alice | 200.00", "2 | bob | 7.00"),
				rows(target, "SELECT * FROM CUSTOMER_SALES ORDER BY CUSTOMER_ID"));

		final RunMigrationPipelineCommand again = command(fingerprint());
		again.setResumeRun(report.runId());
		assertTrue(assertThrows(IllegalArgumentException.class, again::run).getMessage().contains("only a failed run"));
	}

	@Test
	void resumeRunsTheChangedStepAndEverythingAfterIt() throws Exception {
		models("CAST(sum(o.AMOUNT) / 7 AS DECIMAL(18,4))", "0.2143");
		final RunMigrationPipelineCommand failed = command(fingerprint());
		assertThrows(RuntimeException.class, failed::run);
		final String failedRun = report(failed).runId();
		execute(source, "UPDATE ORDERS SET AMOUNT = 1");
		models("CAST(sum(o.AMOUNT) AS DECIMAL(12,2))");

		final RunMigrationPipelineCommand resumed = command(fingerprint());
		resumed.setResumeRun(failedRun);
		resumed.run();
		final MigrationPipelineReport report = report(resumed);
		assertEquals(failedRun, report.step(Step.LOAD).carriedFrom());
		assertNull(report.step(Step.MODELS).carriedFrom());
		assertEquals("unit tests passed: 1, models built: 1", report.step(Step.MODELS).detail());
		assertNull(report.step(Step.DATA_TESTS).carriedFrom());
		// The models were built from the rows of the carried load.
		assertEquals(List.of("1 | alice | 200.00", "2 | bob | 120.00"),
				rows(target, "SELECT * FROM CUSTOMER_SALES ORDER BY CUSTOMER_ID"));
	}

	@Test
	void resumesOnlyTheLatestFailedRunOnTheSameEngine() throws Exception {
		final String approved = fingerprint();
		execute(target,
				"CREATE TABLE CUSTOMER_SALES(CUSTOMER_ID INTEGER NOT NULL PRIMARY KEY,"
						+ " NAME VARCHAR(50) NOT NULL, TOTAL DECIMAL(12,2))",
				"INSERT INTO CUSTOMER_SALES VALUES (9, 'x', 1)");
		final RunMigrationPipelineCommand first = command(approved);
		assertThrows(RuntimeException.class, first::run);
		final String firstRun = report(first).runId();

		RunMigrationPipelineCommand resume = command(approved);
		resume.setResumeRun("../" + firstRun);
		assertTrue(assertThrows(IllegalArgumentException.class, resume::run).getMessage().contains("run ID"));

		resume = command(approved);
		resume.setResumeRun(firstRun);
		resume.setFullRefresh(true);
		assertTrue(assertThrows(IllegalArgumentException.class, resume::run).getMessage().contains("fullRefresh"));

		try (HikariDataSource other = new HikariDataSource()) {
			other.setJdbcUrl("jdbc:duckdb:" + directory.resolve("other.duckdb").toString().replace('\\', '/'));
			resume = command(approved);
			resume.setDataSource(other);
			resume.setResumeRun(firstRun);
			assertTrue(
					assertThrows(IllegalArgumentException.class, resume::run).getMessage().contains("another engine"));
		}
		assertEquals(1, Files.list(directory.resolve("runs")).count(), "a rejected resume creates no run");

		// A later run, here one that fails to load into the loaded engine, can have
		// changed the engine.
		assertThrows(RuntimeException.class, command(approved)::run);
		resume = command(approved);
		resume.setResumeRun(firstRun);
		assertTrue(assertThrows(IllegalArgumentException.class, resume::run).getMessage().contains("latest"));
	}

	private String fingerprint() throws Exception {
		return command(null).validateInputs().fingerprint();
	}

	private RunMigrationPipelineCommand command(final String fingerprint) throws Exception {
		Files.createDirectories(directory.resolve("runs"));
		final RunMigrationPipelineCommand command = new RunMigrationPipelineCommand();
		command.setConfigurationFile(directory.resolve("pipeline.yaml").toFile());
		command.setWorkspaceDirectory(directory.resolve("runs").toFile());
		command.setSourceDataSource(source);
		command.setDataSource(engine);
		command.setTargetDataSource(target);
		command.setCloseDataSource(false);
		command.setAllowExecution(fingerprint != null);
		command.setExpectedConfigurationFingerprint(fingerprint);
		return command;
	}

	private static MigrationPipelineReport report(final RunMigrationPipelineCommand command) throws Exception {
		return new JsonConverter().fromJsonString(Files.readString(command.getReportFile()),
				MigrationPipelineReport.class);
	}

	private void models(final String totalExpression) throws Exception {
		models(totalExpression, "1.50");
	}

	private void models(final String totalExpression, final String expected) throws Exception {
		write("models.yaml", MODELS.replace("AMOUNT_EXPRESSION", totalExpression).replace("EXPECTED", expected)
				.replace("MIN_ROWS", "1"));
	}

	private void write(final String name, final String text) throws Exception {
		Files.writeString(directory.resolve(name), text, StandardCharsets.UTF_8);
	}

	private static JDBCDataSource hsql() {
		final JDBCDataSource dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:pipeline_" + UUID.randomUUID());
		dataSource.setUser("SA");
		dataSource.setPassword("");
		return dataSource;
	}

	private static void execute(final DataSource dataSource, final String... sql) throws Exception {
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			for (final String text : sql) {
				statement.execute(text);
			}
		}
	}

	private static List<String> rows(final DataSource dataSource, final String sql) throws Exception {
		final List<String> rows = new ArrayList<>();
		try (var connection = dataSource.getConnection();
				var statement = connection.createStatement();
				var resultSet = statement.executeQuery(sql)) {
			final int count = resultSet.getMetaData().getColumnCount();
			while (resultSet.next()) {
				final StringBuilder row = new StringBuilder();
				for (int i = 1; i <= count; i++) {
					row.append(i == 1 ? "" : " | ").append(resultSet.getString(i));
				}
				rows.add(row.toString());
			}
		}
		return rows;
	}
}
