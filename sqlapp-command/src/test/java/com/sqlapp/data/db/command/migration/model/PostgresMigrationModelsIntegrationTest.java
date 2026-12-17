/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;
import com.sqlapp.data.db.command.migration.pipeline.*;
import com.sqlapp.util.JsonConverter;
import com.zaxxer.hikari.HikariDataSource;
import org.hsqldb.jdbc.JDBCDataSource;

/** Opt-in PostgreSQL integration. Creates only a uniquely named test schema. */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_POSTGRES_MODELS_URL", matches = ".+")
class PostgresMigrationModelsIntegrationTest {
	@TempDir
	Path directory;
	HikariDataSource database;
	String schema;

	@BeforeEach
	void connect() throws Exception {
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

	@Test
	void commandBuildsTestsAndRollsBackRowsAndFingerprint() throws Exception {
		var first = command(yaml("value", 1));
		first.run();
		assertTrue(first.getResult().isSuccess());
		String comment = (String) scalar("SELECT obj_description('" + schema + ".fact'::regclass,'pg_class')");
		sql("UPDATE " + schema + ".raw SET value=20");
		String twoModels = yaml("value", 1).replace("unitTests:", "  - name: broken\n    schema: " + schema
				+ "\n    materialized: table\n    query: SELECT 1/0 AS id\nunitTests:");
		var modelFailure = command(twoModels);
		modelFailure.setUnitTestsEnabled(false);
		assertThrows(CommandException.class, modelFailure::run);
		assertEquals(MigrationModelRunner.Status.ROLLED_BACK, modelFailure.getResult().models().getFirst().status());
		assertEquals(10, scalar("SELECT value FROM " + schema + ".fact"));

		var failed = command(yaml("value", 2));
		assertThrows(CommandException.class, failed::run);
		assertEquals(10, scalar("SELECT value FROM " + schema + ".fact"));
		assertEquals(comment, scalar("SELECT obj_description('" + schema + ".fact'::regclass,'pg_class')"));
		var changed = command(yaml("value + 0", 1));
		changed.setUnitTestsEnabled(false);
		assertThrows(CommandException.class, changed::run);
		var broken = command(yaml("1 / (value-value)", 1));
		broken.setUnitTestsEnabled(false);
		broken.setFullRefresh(true);
		assertThrows(CommandException.class, broken::run);
		assertEquals(10, scalar("SELECT value FROM " + schema + ".fact"));
		var refresh = command(yaml("value + 0", 1));
		refresh.setUnitTestsEnabled(false);
		refresh.setFullRefresh(true);
		refresh.run();
		assertEquals(20, scalar("SELECT value FROM " + schema + ".fact"));
	}

	@Test
	void pipelinePublishesAndResumesUsingExistingReports() throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml("value", 1));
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
		Files.writeString(directory.resolve("pipeline.yaml"),
				Files.readString(directory.resolve("pipeline.yaml")).replace("models:", "load: load.yaml\nmodels:"));
		var source = new JDBCDataSource();
		source.setUrl("jdbc:hsqldb:mem:pgsource_" + UUID.randomUUID());
		source.setUser("SA");
		source.setPassword("");
		try (var c = source.getConnection(); var st = c.createStatement()) {
			st.execute("CREATE TABLE \"raw\" (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" INTEGER)");
			st.execute("INSERT INTO \"raw\" VALUES (1,10)");
		}
		var target = new JDBCDataSource();
		target.setUrl("jdbc:hsqldb:mem:pgmodels_" + UUID.randomUUID());
		target.setUser("SA");
		target.setPassword("");
		var review = pipeline(target, null);
		review.setSourceDataSource(source);
		String fingerprint = review.validateInputs().fingerprint();
		var run = pipeline(target, fingerprint);
		run.setSourceDataSource(source);
		run.run();
		var report = new JsonConverter().fromJsonString(Files.readString(run.getReportFile()),
				MigrationPipelineReport.class);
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
		var failed = pipeline(target, fingerprint);
		failed.setSourceDataSource(source);
		assertThrows(CommandException.class, failed::run);
		var failedReport = new JsonConverter().fromJsonString(Files.readString(failed.getReportFile()),
				MigrationPipelineReport.class);
		assertEquals(MigrationPipelineReport.Status.FAILED,
				failedReport.step(MigrationPipelineReport.Step.PUBLISH).status());
		assertEquals(MigrationPipelineReport.Status.SUCCEEDED,
				failedReport.step(MigrationPipelineReport.Step.MODELS).status());
		try (var c = target.getConnection(); var st = c.createStatement()) {
			st.execute("ALTER TABLE \"fact\" DROP CONSTRAINT reject_publish");
		}
		var resume = pipeline(target, fingerprint);
		resume.setSourceDataSource(source);
		resume.setResumeRun(failedReport.runId());
		resume.run();
		var resumed = new JsonConverter().fromJsonString(Files.readString(resume.getReportFile()),
				MigrationPipelineReport.class);
		assertEquals(MigrationPipelineReport.Status.SUCCEEDED, resumed.status());
		assertEquals(failedReport.runId(), resumed.step(MigrationPipelineReport.Step.MODELS).carriedFrom());
		assertEquals(report.engineIdentity(), resumed.engineIdentity());
		try (var c = target.getConnection();
				var st = c.createStatement();
				var rows = st.executeQuery("SELECT \"value\" FROM \"fact\"")) {
			assertTrue(rows.next());
			assertEquals(10, rows.getInt(1));
			assertFalse(rows.next());
		}
	}

	MigrationModelPlan mixedPlan() {
		return MigrationModelPlan.of(List.of(
				new MigrationModel("a", schema, "SELECT id, value FROM " + schema + ".raw",
						MigrationModel.Materialization.TABLE, Map.of()),
				new MigrationModel("b", schema, "SELECT id, value * 2 AS doubled FROM /*$ref*/a",
						MigrationModel.Materialization.VIEW, Map.of()),
				new MigrationModel("c", schema, "SELECT sum(doubled) AS total FROM /*$ref*/b",
						MigrationModel.Materialization.TABLE, Map.of())),
				List.of());
	}

	@Test
	void runnerRebuildsMixedTableViewTableChainRepeatedly() throws Exception {
		var plan = mixedPlan();
		for (int value : List.of(10, 15, 20)) {
			sql("UPDATE " + schema + ".raw SET value=" + value);
			try (var connection = database.getConnection()) {
				var result = MigrationModelRunner.run(connection, plan);
				assertTrue(result.isSuccess());
				assertTrue(result.transactional());
				assertNotNull(result.runId());
				assertNotNull(result.evidence().transactionId());
			}
			assertEquals(java.math.BigInteger.valueOf(value * 2L),
					new java.math.BigInteger(scalar("SELECT total FROM " + schema + ".c").toString()));
		}
	}

	/** Delegates to a real connection; commit and rollback can be made to fail. */
	static java.sql.Connection failing(java.sql.Connection real, boolean commitThenFail, boolean failCommit,
			boolean failRollback, List<String> calls) {
		return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
				PostgresMigrationModelsIntegrationTest.class.getClassLoader(),
				new Class<?>[] { java.sql.Connection.class }, (proxy, method, args) -> {
					calls.add(method.getName() + (args == null || args.length != 1 ? "" : "(" + args[0] + ")"));
					if (method.getName().equals("commit") && failCommit) {
						if (commitThenFail)
							real.commit();
						throw new java.sql.SQLException("acknowledgement lost", "08006");
					}
					if (method.getName().equals("rollback") && (args == null) && failRollback)
						throw new java.sql.SQLException("connection lost", "08006");
					try {
						return method.invoke(real, args);
					} catch (java.lang.reflect.InvocationTargetException e) {
						throw e.getCause();
					}
				});
	}

	@Test
	void lostCommitAcknowledgementIsUncertainAndCarriesTheTransactionId() throws Exception {
		for (boolean committed : List.of(false, true)) {
			var plan = mixedPlan();
			List<MigrationModelRunner.CommitAttempt> attempts = new ArrayList<>();
			List<String> calls = new ArrayList<>();
			try (var real = database.getConnection()) {
				var connection = failing(real, committed, true, false, calls);
				var options = new MigrationModelRunner.Options(false, List.of(),
						com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.DEFAULT, attempts::add);
				var failure = assertThrows(MigrationModelTransactionException.class,
						() -> MigrationModelRunner.run(connection, plan, plan.models(), options));
				assertEquals(MigrationModelTransactionException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
				assertEquals(1, attempts.size());
				assertEquals(attempts.getFirst().evidence(), failure.evidence());
				assertEquals(attempts.getFirst().runId(), failure.runId());
				assertTrue(failure.getMessage().contains(failure.evidence().statusQuery()), failure.getMessage());
				assertFalse(calls.contains("setAutoCommit(true)"), calls.toString());
				real.rollback();
				real.setAutoCommit(true);
			}
			// The documented query tells the operator what really happened.
			assertEquals(committed ? "committed" : "aborted", scalar(attempts.getFirst().evidence().statusQuery()));
			sql("DROP SCHEMA " + schema + " CASCADE");
			connect();
		}
	}

	@Test
	void unacknowledgedRollbackIsUncertainAndLeavesAutoCommitAlone() throws Exception {
		var plan = MigrationModelPlan.of(List.of(
				new MigrationModel("a", schema, "SELECT 1 AS id", MigrationModel.Materialization.TABLE, Map.of()),
				new MigrationModel("b", schema, "SELECT 1/0 AS id", MigrationModel.Materialization.TABLE, Map.of())),
				List.of());
		List<String> calls = new ArrayList<>();
		try (var real = database.getConnection()) {
			var connection = failing(real, false, false, true, calls);
			var failure = assertThrows(MigrationModelTransactionException.class,
					() -> MigrationModelRunner.run(connection, plan));
			assertEquals(MigrationModelTransactionException.Outcome.ROLLBACK_UNCONFIRMED, failure.outcome());
			assertNotNull(failure.evidence());
			assertFalse(calls.contains("setAutoCommit(true)"), calls.toString());
			assertFalse(calls.contains("commit"), calls.toString());
			real.rollback();
			real.setAutoCommit(true);
		}
		assertNull(scalar("SELECT to_regclass('" + schema + ".a')"));
	}

	@Test
	void commandReplacesWithDeleteAndReportsTransaction() throws Exception {
		var command = command(yaml("value", 1));
		command.setReplacement(com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement.DELETE);
		command.setLockTimeout(java.time.Duration.ofSeconds(1));
		command.setStateFile(directory.resolve("state.json").toFile());
		command.run();
		assertEquals(com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement.DELETE,
				command.getResult().evidence().replacement());
		assertEquals(1000L, command.getResult().evidence().lockTimeoutMillis());
		assertTrue(Files.exists(directory.resolve("state.json")));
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
		return command;
	}

	@Test
	void runnerRejectsAConnectionWithAnOpenCallerTransaction() throws Exception {
		var plan = MigrationModelPlan.of(List.of(new MigrationModel("caller_view", schema, "SELECT 1 AS id",
				MigrationModel.Materialization.VIEW, Map.of(), List.of(), List.of())), List.of());
		try (var connection = database.getConnection()) {
			connection.setAutoCommit(false);
			try (var statement = connection.createStatement()) {
				statement.execute("INSERT INTO " + schema + ".raw VALUES (2,20)");
			}
			var failure = assertThrows(IllegalArgumentException.class,
					() -> MigrationModelRunner.run(connection, plan));
			assertTrue(failure.getMessage().contains("does not join"), failure.getMessage());
			assertFalse(connection.getAutoCommit());
			connection.rollback();
		}
		assertEquals(1L, scalar("SELECT count(*) FROM " + schema + ".raw"));
		assertNull(scalar("SELECT to_regclass('" + schema + ".caller_view')"));
	}

	/** The database, whose first commit fails after or instead of committing. */
	javax.sql.DataSource losingFirstCommit(boolean commitThenFail) {
		var pending = new java.util.concurrent.atomic.AtomicBoolean(true);
		return (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { javax.sql.DataSource.class }, (proxy, method, args) -> {
					Object value;
					try {
						value = method.invoke(database, args);
					} catch (java.lang.reflect.InvocationTargetException e) {
						throw e.getCause();
					}
					if (!method.getName().equals("getConnection"))
						return value;
					var real = (java.sql.Connection) value;
					return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
							new Class<?>[] { java.sql.Connection.class }, (p2, m2, a2) -> {
								if (m2.getName().equals("commit") && pending.getAndSet(false)) {
									if (commitThenFail)
										real.commit();
									throw new java.sql.SQLException("acknowledgement lost", "08006");
								}
								try {
									return m2.invoke(real, a2);
								} catch (java.lang.reflect.InvocationTargetException e) {
									throw e.getCause();
								}
							});
				});
	}

	@Test
	void resumeLooksUpALostModelsCommit() throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml("value", 1));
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
		for (boolean committed : List.of(true, false)) {
			var target = new JDBCDataSource();
			target.setUrl("jdbc:hsqldb:mem:pgmodels_" + UUID.randomUUID());
			target.setUser("SA");
			target.setPassword("");
			String fingerprint = pipeline(target, null).validateInputs().fingerprint();
			var lost = pipeline(target, fingerprint);
			lost.setDataSource(losingFirstCommit(committed));
			assertThrows(CommandException.class, lost::run);
			var lostReport = new JsonConverter().fromJsonString(Files.readString(lost.getReportFile()),
					MigrationPipelineReport.class);
			assertEquals(MigrationPipelineReport.Status.FAILED,
					lostReport.step(MigrationPipelineReport.Step.MODELS).status());
			var record = lost.getReportFile().resolveSibling("models-uncertain-commit.json");
			assertTrue(Files.isRegularFile(record));
			assertEquals(committed ? 1L : 0L, scalar("SELECT count(*) FROM pg_catalog.pg_tables WHERE schemaname = '"
					+ schema + "' AND tablename = 'fact'"));

			var resume = pipeline(target, fingerprint);
			resume.setResumeRun(lostReport.runId());
			resume.run();
			var resumed = new JsonConverter().fromJsonString(Files.readString(resume.getReportFile()),
					MigrationPipelineReport.class);
			assertEquals(MigrationPipelineReport.Status.SUCCEEDED, resumed.status());
			var models = resumed.step(MigrationPipelineReport.Step.MODELS);
			if (committed) {
				assertEquals(lostReport.runId(), models.carriedFrom());
				assertTrue(models.detail().contains("commit confirmed"), models.detail());
				assertEquals(lostReport.runId(), resumed.step(MigrationPipelineReport.Step.DATA_TESTS).carriedFrom());
			} else {
				assertNull(models.carriedFrom());
			}
			try (var c = target.getConnection();
					var st = c.createStatement();
					var rows = st.executeQuery("SELECT \"value\" FROM \"fact\"")) {
				assertTrue(rows.next());
				assertEquals(10, rows.getInt(1));
			}
			sql("DROP TABLE IF EXISTS " + schema + ".fact");
		}
	}

	@Test
	void resumeRefusesAnUnconfirmedModelsCommit() throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml("value", 1));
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
		var target = new JDBCDataSource();
		target.setUrl("jdbc:hsqldb:mem:pgmodels_" + UUID.randomUUID());
		target.setUser("SA");
		target.setPassword("");
		String fingerprint = pipeline(target, null).validateInputs().fingerprint();
		var lost = pipeline(target, fingerprint);
		lost.setDataSource(losingFirstCommit(false));
		assertThrows(CommandException.class, lost::run);
		var record = lost.getReportFile().resolveSibling("models-uncertain-commit.json");
		// A transaction ID the server has not assigned yet cannot be confirmed.
		Files.writeString(record, Files.readString(record).replaceAll("\"transactionId\"\\s*:\\s*\"\\d+\"",
				"\"transactionId\":\"999999999999\""));
		var lostReport = new JsonConverter().fromJsonString(Files.readString(lost.getReportFile()),
				MigrationPipelineReport.class);
		var resume = pipeline(target, fingerprint);
		resume.setResumeRun(lostReport.runId());
		var failure = assertThrows(IllegalArgumentException.class, resume::run);
		assertTrue(failure.getMessage().contains("pg_xact_status"), failure.getMessage());
	}

	@Test
	void runnerRebuildsChangedStructuresInPlanOrder() throws Exception {
		try (var connection = database.getConnection()) {
			assertTrue(MigrationModelRunner.run(connection, mixedPlan()).isSuccess());
		}
		// a returns one more column (found while building it) and b becomes a table.
		var changed = MigrationModelPlan.of(List.of(
				new MigrationModel("a", schema, "SELECT id, value, 1 AS extra FROM " + schema + ".raw",
						MigrationModel.Materialization.TABLE, Map.of()),
				new MigrationModel("b", schema, "SELECT id, value * 3 AS doubled FROM /*$ref*/a",
						MigrationModel.Materialization.TABLE, Map.of()),
				new MigrationModel("c", schema, "SELECT sum(doubled) AS total FROM /*$ref*/b",
						MigrationModel.Materialization.TABLE, Map.of())),
				List.of());
		try (var connection = database.getConnection()) {
			var refused = assertThrows(IllegalArgumentException.class,
					() -> MigrationModelRunner.run(connection, changed));
			assertTrue(refused.getMessage().contains("rebuildStructure"), refused.getMessage());
			var rebuild = new com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings(
					com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement.AUTO, null, true);
			var result = MigrationModelRunner.run(connection, changed, changed.models(),
					new MigrationModelRunner.Options(false, List.of(), rebuild, null));
			assertTrue(result.isSuccess());
			assertTrue(result.models().get(0).message().startsWith("rebuilt "), result.models().get(0).message());
			assertTrue(connection.getAutoCommit());
		}
		assertEquals("r", scalar("SELECT relkind::text FROM pg_class WHERE oid='" + schema + ".b'::regclass"));
		assertEquals(1, scalar("SELECT extra FROM " + schema + ".a"));
		assertEquals("30", scalar("SELECT total FROM " + schema + ".c").toString());
	}

	@Test
	void commandAndPipelineReviewRebuildsBeforeTheRun() throws Exception {
		String models = """
				models:
				  - name: fact
				    schema: %s
				    materialized: table
				    columns:
				      - {name: id, type: INT}
				%s    primaryKey: [id]
				    query: SELECT id%s FROM %s.raw
				  - name: facts
				    schema: %s
				    materialized: view
				    query: SELECT * FROM /*$ref*/fact
				""";
		var first = command(models.formatted(schema, "", "", schema, schema));
		first.run();
		sql("CREATE INDEX fact_extra ON " + schema + ".fact (id)");
		String changed = models.formatted(schema, "      - {name: value, type: INT}\n", ", value", schema, schema);
		assertThrows(RuntimeException.class, () -> command(changed).run());
		assertEquals(1L, scalar("SELECT count(*) FROM pg_indexes WHERE indexname='fact_extra'"));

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
		var target = new JDBCDataSource();
		target.setUrl("jdbc:hsqldb:mem:pgrebuild_" + UUID.randomUUID());
		target.setUser("SA");
		target.setPassword("");
		var plain = pipeline(target, null);
		var review = pipeline(target, null);
		review.setRebuildStructure(true);
		assertNotEquals(plain.validateInputs().fingerprint(), review.validateInputs().fingerprint());
		review.run();
		assertEquals(1, review.getModelRebuildReview().size(), review.getModelRebuildReview().toString());
		assertTrue(review.getModelRebuildReview().get(0).contains("fact_extra"));
		assertEquals(1L, scalar("SELECT count(*) FROM pg_indexes WHERE indexname='fact_extra'"));

		var rebuild = command(changed);
		rebuild.setRebuildStructure(true);
		rebuild.run();
		assertEquals(1, rebuild.getRebuildReview().size());
		assertTrue(rebuild.getRebuildReview().get(0).contains("\"facts\""), rebuild.getRebuildReview().get(0));
		assertTrue(rebuild.getResult().models().get(0).message().contains("fact_extra"));
		assertEquals(10, scalar("SELECT value FROM " + schema + ".facts"));
		assertEquals(0L, scalar("SELECT count(*) FROM pg_indexes WHERE indexname='fact_extra'"));
	}
}
