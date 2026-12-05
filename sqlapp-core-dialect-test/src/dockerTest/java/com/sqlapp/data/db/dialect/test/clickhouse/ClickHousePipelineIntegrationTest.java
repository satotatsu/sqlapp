/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Properties;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand;
import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.Step;
import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.Status;

/**
 * Embedded source/target and owned ClickHouse; no external database bindings.
 */
class ClickHousePipelineIntegrationTest extends ClickHouseDockerTestSupport {
	@TempDir
	Path directory;

	@Test
	void uncertainModelPublicationPersistsSafeRecoveryEvidenceAndResumeKeepsOldStages() throws Exception {
		try (var fixture = new Fixture()) {
			DataSource failing = (DataSource) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
						try {
							Object value = method.invoke(fixture.engine, args);
							if (!method.getName().equals("getConnection"))
								return value;
							var connection = (java.sql.Connection) value;
							return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
									new Class<?>[] { java.sql.Connection.class }, (cp, cm, ca) -> {
										try {
											Object result = cm.invoke(connection, ca);
											if (!cm.getName().equals("prepareStatement")
													|| !ca[0].toString().startsWith("RENAME TABLE "))
												return result;
											return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
													new Class<?>[] { java.sql.PreparedStatement.class },
													(sp, sm, sa) -> {
														try {
															Object answer = sm.invoke(result, sa);
															if (sm.getName().equals("execute"))
																throw new java.sql.SQLException(
																		"Injected secret row value", "08006");
															return answer;
														} catch (java.lang.reflect.InvocationTargetException failure) {
															throw failure.getCause();
														}
													});
										} catch (java.lang.reflect.InvocationTargetException failure) {
											throw failure.getCause();
										}
									});
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			var failed = fixture.command(null);
			failed.setDataSource(failing);
			assertThrows(RuntimeException.class, failed::run);
			assertEquals(Status.FAILED, failed.getReport().step(Step.MODELS).status());
			assertEquals(Status.NOT_RUN, failed.getReport().step(Step.PUBLISH).status());
			String evidence = Files.readString(Path.of(failed.getReport().step(Step.MODELS).resultFile()));
			for (String field : java.util.List.of("UNCERTAIN", "replacementUuid=", "publishingStage=",
					"_sqlapp_model_"))
				assertTrue(evidence.contains(field), evidence);
			assertFalse(evidence.contains("Injected secret row value"), evidence);
			assertEquals("2", fixture.scalar(fixture.engine, "SELECT count() FROM RESULT"));
			assertEquals("1", fixture.scalar(fixture.engine, "SELECT count() FROM system.tables WHERE database='"
					+ fixture.database + "' AND startsWith(name,'_sqlapp_model_')"));
			var resumed = fixture.run(failed.getReport().runId());
			assertEquals(Status.SUCCEEDED, resumed.getReport().status());
			assertEquals(failed.getReport().runId(), resumed.getReport().step(Step.LOAD).carriedFrom());
			assertEquals("1", fixture.scalar(fixture.engine, "SELECT count() FROM system.tables WHERE database='"
					+ fixture.database + "' AND startsWith(name,'_sqlapp_model_')"));
		}
	}

	@Test
	void changedTargetUuidIsRejectedBeforeAnyStageOrPublication() throws Exception {
		try (var fixture = new Fixture()) {
			String create = "CREATE TABLE RAW(ID Int32, NAME Nullable(String), AMOUNT Nullable(Decimal(12,2))) ENGINE=MergeTree ORDER BY ID";
			fixture.execute(fixture.engine, create, "INSERT INTO RAW VALUES(99,'old',9)");
			Path load = directory.resolve("load.yaml");
			Files.writeString(load, Files.readString(load).replace("CREATE_MISSING", "REQUIRE_EXISTING")
					.replace("createForeignKeys: false\n", "") + "targetPreparation: TABLE_REPLACE\n");
			var service = new com.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService();
			var bindings = java.util.Map.of("src", fixture.source, "work", fixture.engine);
			var review = service.review(load, bindings, Files.createDirectory(directory.resolve("drift")));
			fixture.execute(fixture.engine, "DROP TABLE RAW SYNC", create, "INSERT INTO RAW VALUES(77,'changed',7)");
			var failure = assertThrows(
					com.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService.ExecutionException.class,
					() -> service.execute(review, bindings));
			assertEquals("REVALIDATION", failure.outcome().phase().name());
			assertEquals("NOT_STARTED", failure.outcome().tableReplacement().tables().getFirst().state().name());
			assertEquals("77", fixture.scalar(fixture.engine, "SELECT ID FROM RAW"));
			assertEquals("0", fixture.scalar(fixture.engine, "SELECT count() FROM system.tables WHERE database='"
					+ fixture.database + "' AND startsWith(name,'SQLAPP_PUB_')"));
		}
	}

	@Test
	void publicationProviderPreservesNativeLayoutAndGuardsUuidAndDependencies() throws Exception {
		try (var fixture = new Fixture(); var connection = fixture.engine.getConnection()) {
			fixture.execute(fixture.engine,
					"CREATE TABLE NATIVE(ID Int32, NAME String, INDEX by_name NAME TYPE bloom_filter GRANULARITY 1, PROJECTION by_id (SELECT ID ORDER BY ID)) ENGINE=MergeTree ORDER BY ID",
					"INSERT INTO NATIVE VALUES(99,'old')");
			var provider = com.sqlapp.jdbc.bulk.TablePublicationProvider
					.resolve(com.sqlapp.data.db.dialect.clickhouse.DialectHolder.defaultDialect);
			var table = new com.sqlapp.data.schemas.Table("NATIVE").setSchemaName(fixture.database);
			var stage = new com.sqlapp.data.schemas.Table("STAGE").setSchemaName(fixture.database);
			var original = provider.inspect(connection, java.util.List.of(table))
					.get(com.sqlapp.jdbc.bulk.TablePublicationProvider.identity(table));
			provider.createStage(connection, table, stage);
			String ddl = fixture.scalar(fixture.engine, "SHOW CREATE TABLE STAGE");
			assertTrue(ddl.contains("by_name"), ddl);
			assertTrue(ddl.contains("by_id"), ddl);
			var stageSnapshot = provider.inspect(connection, java.util.List.of(stage))
					.get(com.sqlapp.jdbc.bulk.TablePublicationProvider.identity(stage));
			assertThrows(IllegalStateException.class, () -> provider.dropStage(connection, stage, original.objectId()));
			provider.publish(connection, table, stage, original, stageSnapshot);
			assertEquals("0", fixture.scalar(fixture.engine, "SELECT count() FROM NATIVE"));
			assertThrows(IllegalStateException.class,
					() -> provider.publish(connection, table, stage, original, stageSnapshot));
			provider.dropStage(connection, stage, original.objectId());
			fixture.execute(fixture.engine,
					"CREATE MATERIALIZED VIEW DEP ENGINE=MergeTree ORDER BY ID AS SELECT ID FROM NATIVE");
			assertThrows(IllegalArgumentException.class, () -> provider.inspect(connection, java.util.List.of(table)));
			fixture.execute(fixture.engine, "DROP TABLE DEP SYNC", "CREATE ROW POLICY native_policy ON "
					+ fixture.database + ".NATIVE FOR SELECT USING ID > 0 TO ALL");
			try {
				assertThrows(IllegalArgumentException.class,
						() -> provider.inspect(connection, java.util.List.of(table)));
			} finally {
				fixture.execute(fixture.engine, "DROP ROW POLICY native_policy ON " + fixture.database + ".NATIVE");
			}
		}
	}

	@Test
	void tableReplacementCopyFailureKeepsExistingRowsAndRetainsStageEvidence() throws Exception {
		try (var fixture = new Fixture()) {
			fixture.execute(fixture.engine,
					"CREATE TABLE RAW(ID Int32, NAME Nullable(String), AMOUNT Nullable(Decimal(12,2))) ENGINE=MergeTree ORDER BY ID",
					"INSERT INTO RAW VALUES(99,'old',9)");
			Path load = directory.resolve("load.yaml");
			Files.writeString(load, Files.readString(load).replace("CREATE_MISSING", "REQUIRE_EXISTING")
					.replace("createForeignKeys: false\n", "") + "targetPreparation: TABLE_REPLACE\n");
			DataSource failing = intercept(fixture.engine, "INSERT", false);
			var service = new com.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService();
			var bindings = java.util.Map.of("src", fixture.source, "work", failing);
			var review = service.review(load, bindings, Files.createDirectory(directory.resolve("failed-copy")));
			var failure = assertThrows(
					com.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService.ExecutionException.class,
					() -> service.execute(review, bindings));
			var status = failure.outcome().tableReplacement();
			assertEquals("STAGED", status.tables().getFirst().state().name());
			assertTrue(Files.readString(Path.of(status.journalFile())).contains("STAGED"));
			assertEquals("99", fixture.scalar(fixture.engine, "SELECT ID FROM RAW"));
			assertTrue(failure.outcome().completedTasks().isEmpty());
			String journal = Files.readString(Path.of(status.journalFile()));
			var replay = assertThrows(
					com.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService.ExecutionException.class,
					() -> service.execute(review, bindings));
			assertFalse(replay.outcome().tableReplacement().journalCurrent());
			assertEquals(journal, Files.readString(Path.of(status.journalFile())));
			assertEquals(Status.SUCCEEDED, fixture.run(null).getReport().status());
			assertEquals("2", fixture.scalar(fixture.engine, "SELECT count() FROM RAW"));
		}
	}

	@Test
	void lostExchangeResponseRetainsUncertainUuidEvidenceWithoutCleanup() throws Exception {
		try (var fixture = new Fixture()) {
			fixture.execute(fixture.engine,
					"CREATE TABLE RAW(ID Int32, NAME Nullable(String), AMOUNT Nullable(Decimal(12,2))) ENGINE=MergeTree ORDER BY ID",
					"INSERT INTO RAW VALUES(99,'old',9)", "CREATE TABLE EXTRA AS RAW",
					"INSERT INTO EXTRA VALUES(99,'old',9)");
			fixture.execute(fixture.source, "CREATE TABLE EXTRA AS (SELECT * FROM RAW) WITH DATA");
			Path load = directory.resolve("load.yaml");
			Files.writeString(load,
					Files.readString(load).replace("CREATE_MISSING", "REQUIRE_EXISTING")
							.replace("tables: [RAW]", "tables: [RAW, EXTRA]").replace("createForeignKeys: false\n", "")
							+ "targetPreparation: TABLE_REPLACE\n");
			var service = new com.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService();
			var bindings = java.util.Map.of("src", fixture.source, "work",
					intercept(fixture.engine, "EXCHANGE TABLES", true, 2));
			var review = service.review(load, bindings, Files.createDirectory(directory.resolve("uncertain")));
			var failure = assertThrows(
					com.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService.ExecutionException.class,
					() -> service.execute(review, bindings));
			var status = failure.outcome().tableReplacement();
			var table = status.tables().get(1);
			assertEquals("PUBLISHED", status.tables().getFirst().state().name());
			assertEquals("UNCERTAIN", table.state().name());
			assertTrue(Files.readString(Path.of(status.journalFile())).contains("UNCERTAIN"));
			assertEquals("2", fixture.scalar(fixture.engine, "SELECT count() FROM RAW"));
			assertEquals("99", fixture.scalar(fixture.engine, "SELECT ID FROM " + table.target().stage()));
			assertEquals(table.target().original().objectId(),
					fixture.scalar(fixture.engine, "SELECT toString(uuid) FROM system.tables WHERE database='"
							+ fixture.database + "' AND name='" + table.target().stage() + "'"));
			assertEquals(java.util.List.of(status.tables().getFirst().target().taskId()),
					failure.outcome().completedTasks());
		}
	}

	private DataSource intercept(DataSource delegate, String prefix, boolean after) {
		return intercept(delegate, prefix, after, 1);
	}

	private DataSource intercept(DataSource delegate, String prefix, boolean after, int failAt) {
		var calls = new java.util.concurrent.atomic.AtomicInteger();
		return (DataSource) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DataSource.class }, (p, m, a) -> {
					try {
						Object value = m.invoke(delegate, a);
						if (!m.getName().equals("getConnection"))
							return value;
						var connection = (java.sql.Connection) value;
						return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { java.sql.Connection.class }, (cp, cm, ca) -> {
									try {
										if (cm.getName().equals("prepareStatement")
												&& ca[0].toString().stripLeading().startsWith(prefix) && !after)
											throw new java.sql.SQLException("Injected copy failure");
										Object result = cm.invoke(connection, ca);
										if (!cm.getName().equals("createStatement"))
											return result;
										return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
												new Class<?>[] { java.sql.Statement.class }, (sp, sm, sa) -> {
													try {
														Object answer = sm.invoke(result, sa);
														if (after && sm.getName().equals("execute")
																&& sa[0].toString().startsWith(prefix)
																&& calls.incrementAndGet() == failAt)
															throw new java.sql.SQLException("Injected lost response");
														return answer;
													} catch (java.lang.reflect.InvocationTargetException failure) {
														throw failure.getCause();
													}
												});
									} catch (java.lang.reflect.InvocationTargetException failure) {
										throw failure.getCause();
									}
								});
					} catch (java.lang.reflect.InvocationTargetException failure) {
						throw failure.getCause();
					}
				});
	}

	@Test
	void repeatedLoadReplacesNativeInputWithoutAppendingRows() throws Exception {
		try (var fixture = new Fixture()) {
			fixture.execute(fixture.engine,
					"CREATE TABLE RAW(ID Int32, NAME Nullable(String), AMOUNT Nullable(Decimal(12,2))) ENGINE=MergeTree ORDER BY ID",
					"INSERT INTO RAW VALUES(99,'old',9)");
			Path load = directory.resolve("load.yaml"), publish = directory.resolve("publish.yaml");
			Files.writeString(load, Files.readString(load).replace("CREATE_MISSING", "REQUIRE_EXISTING")
					.replace("createForeignKeys: false\n", "") + "targetPreparation: TABLE_REPLACE\n");
			Files.writeString(publish, Files.readString(publish) + "targetPreparation: STAGED_REPLACE\n");
			assertEquals(Status.SUCCEEDED, fixture.run(null).getReport().status());
			fixture.execute(fixture.source, "UPDATE RAW SET NAME='replaced' WHERE ID=1", "DELETE FROM RAW WHERE ID=2");
			fixture.models(1);
			var second = fixture.run(null);
			assertEquals(Status.SUCCEEDED, second.getReport().status());
			assertEquals("1", fixture.scalar(fixture.engine, "SELECT count() FROM RAW"));
			assertEquals("replaced", fixture.scalar(fixture.target, "SELECT NAME FROM RESULT WHERE ID=1"));
			String result = Files.readString(Path.of(second.getReport().step(Step.LOAD).resultFile()));
			assertTrue(result.contains("CLEANED"), result);
			assertTrue(result.contains("journalFile"), result);
			assertEquals("0", fixture.scalar(fixture.engine, "SELECT count() FROM system.tables WHERE database='"
					+ fixture.database + "' AND startsWith(name,'SQLAPP_PUB_')"));
		}
	}

	@Test
	void loadsBuildsTestsAndPublishesDeclaredTextAndDecimal() throws Exception {
		try (var fixture = new Fixture()) {
			Path load = directory.resolve("load.yaml"), publish = directory.resolve("publish.yaml");
			Files.writeString(load, Files.readString(load).replace("sourceSchema: PUBLIC\n", "")
					.replace("targetSchema: " + fixture.database + "\n", ""));
			Files.writeString(publish,
					Files.readString(publish).replace("sourceSchema: " + fixture.database + "\n", ""));
			var pipeline = fixture.run(null);
			assertEquals(Status.SUCCEEDED, pipeline.getReport().status());
			for (var step : Step.values())
				assertEquals(Status.SUCCEEDED, pipeline.getReport().step(step).status());
			assertEquals("日本語", fixture.scalar(fixture.target, "SELECT NAME FROM RESULT WHERE ID=1"));
			assertEquals("123.45", fixture.scalar(fixture.target, "SELECT AMOUNT FROM RESULT WHERE ID=1"));
			assertTrue(pipeline.getReport().step(Step.MODELS).detail().contains("no run-wide rollback"));
			String result = Files.readString(Path.of(pipeline.getReport().step(Step.MODELS).resultFile()));
			assertTrue(result.matches("(?s).*\"transactional\"\\s*:\\s*false.*"), result);
			assertTrue(Files.readString(Path.of(pipeline.getReport().step(Step.LOAD).reviewFile()))
					.contains("NON_TRANSACTIONAL_TARGET"));
		}
	}

	@Test
	void completeNativeSourceDdlCannotCreateObjectsInTheWrongNamespace() throws Exception {
		try (var fixture = new Fixture()) {
			String targetDatabase = fixture.database + "_target";
			fixture.execute(fixture.engine, "CREATE DATABASE " + targetDatabase + " ENGINE=Atomic",
					"CREATE TABLE NATIVE_RAW(ID Int32) ENGINE=MergeTree ORDER BY tuple()",
					"INSERT INTO NATIVE_RAW VALUES(1)");
			var properties = new Properties();
			properties.setProperty("user", "default");
			properties.setProperty("password", "");
			var target = (DataSource) Class.forName("com.clickhouse.jdbc.ClickHouseDataSource")
					.getConstructor(String.class, Properties.class)
					.newInstance(sourceUrl().replace("/default", "/" + targetDatabase), properties);
			try {
				Path config = Files.writeString(directory.resolve("native-copy.yaml"), """
						formatVersion: 1
						source: src
						target: dst
						sourceSchema: %s
						targetSchema: %s
						tables: [NATIVE_RAW]
						schemaMode: CREATE_MISSING
						""".formatted(fixture.database, targetDatabase));
				var command = new com.sqlapp.data.db.command.migration.transfer.TransferDatabaseCommand();
				command.setConfigurationFile(config.toFile());
				command.setWorkspaceDirectory(directory.resolve("native-review").toFile());
				command.setSourceDataSource(fixture.engine);
				command.setDataSource(target);
				command.setCloseDataSource(false);
				var failure = assertThrows(RuntimeException.class, command::run);
				assertTrue(failure.getMessage().contains("complete native DDL"), failure.getMessage());
				assertEquals("0", fixture.scalar(target,
						"SELECT count() FROM system.tables WHERE database='" + targetDatabase + "'"));
				assertEquals("1", fixture.scalar(fixture.engine, "SELECT count() FROM NATIVE_RAW"));
			} finally {
				fixture.execute(fixture.engine, "DROP DATABASE " + targetDatabase + " SYNC");
			}
		}
	}

	@Test
	void nativeTargetValidationDoesNotReadMetadataPerTable() throws Exception {
		try (var fixture = new Fixture(); var connection = fixture.engine.getConnection()) {
			fixture.execute(fixture.engine, "CREATE TABLE EMPTY_A(ID Int32) ENGINE=MergeTree ORDER BY tuple()",
					"CREATE TABLE EMPTY_B AS EMPTY_A");
			var queries = new java.util.ArrayList<String>();
			var recording = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { java.sql.Connection.class }, (proxy, method, args) -> {
						if (method.getName().equals("prepareStatement") && args[0].toString().contains("system."))
							queries.add(args[0].toString());
						try {
							return method.invoke(connection, args);
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			var tasks = new java.util.ArrayList<com.sqlapp.jdbc.bulk.BulkMigrationJobTask>();
			for (String name : java.util.List.of("EMPTY_A", "EMPTY_B")) {
				var table = new com.sqlapp.data.schemas.Table(name).setSchemaName(fixture.database);
				table.getColumns().add(
						new com.sqlapp.data.schemas.Column("ID").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
				tasks.add(
						com.sqlapp.jdbc.bulk.BulkMigrationJobTask.builder().taskId(name).sourceTable(table)
								.fullScan(true).requireEmptyTarget(true)
								.options(com.sqlapp.jdbc.bulk.ChunkedBulkMigrationOption.builder().migrationId(name)
										.mode(com.sqlapp.jdbc.bulk.BulkMigrationMode.INSERT).resume(false).build())
								.build());
			}
			com.sqlapp.jdbc.bulk.BulkMigrationTargetValidator.validate(recording,
					com.sqlapp.jdbc.bulk.BulkMigrationJobPlanner.plan(tasks.subList(0, 1)));
			int one = queries.size();
			assertTrue(one > 0);
			queries.clear();
			com.sqlapp.jdbc.bulk.BulkMigrationTargetValidator.validate(recording,
					com.sqlapp.jdbc.bulk.BulkMigrationJobPlanner.plan(tasks));
			assertEquals(one, queries.size(), queries.toString());
		}
	}

	@Test
	void rebuildsIncrementalModelsWithoutLoadAndReplacesTransactionalTarget() throws Exception {
		try (var fixture = new Fixture()) {
			Path models = directory.resolve("models.yaml");
			Files.writeString(models,
					Files.readString(models).replace("materialized: table", "materialized: incremental"));
			assertEquals(Status.SUCCEEDED, fixture.run(null).getReport().status());
			Path pipeline = directory.resolve("pipeline.yaml"), publish = directory.resolve("publish.yaml");
			Files.writeString(pipeline, Files.readString(pipeline).replace("load: load.yaml\n", ""));
			Files.writeString(publish, Files.readString(publish) + "targetPreparation: STAGED_REPLACE\n");
			fixture.execute(fixture.engine, "TRUNCATE TABLE RAW", "INSERT INTO RAW VALUES(1,'更新',239.50),(2,'',0.25)");
			var second = fixture.command(null);
			second.setSourceDataSource(null);
			second.run();
			assertEquals(Status.SKIPPED, second.getReport().step(Step.LOAD).status());
			assertEquals(Status.SUCCEEDED, second.getReport().status());
			assertEquals("更新", fixture.scalar(fixture.target, "SELECT NAME FROM RESULT WHERE ID=1"));
			assertEquals("239.50", fixture.scalar(fixture.target, "SELECT AMOUNT FROM RESULT WHERE ID=1"));
			assertEquals("2", fixture.scalar(fixture.target, "SELECT count(*) FROM RESULT"));
		}
	}

	@Test
	void loadsPrimaryKeySourcesIntoPreparedNativeInputTables() throws Exception {
		try (var fixture = new Fixture()) {
			fixture.execute(fixture.source, "ALTER TABLE RAW ADD PRIMARY KEY(ID)");
			fixture.execute(fixture.engine,
					"CREATE TABLE RAW(ID Int32, NAME Nullable(String), AMOUNT Nullable(Decimal(12,2))) ENGINE=MergeTree ORDER BY ID");
			Path load = directory.resolve("load.yaml");
			Files.writeString(load, Files.readString(load).replace("CREATE_MISSING", "REQUIRE_EXISTING")
					.replace("createForeignKeys: false\n", ""));
			assertEquals(Status.SUCCEEDED, fixture.run(null).getReport().status());
			assertEquals("日本語", fixture.scalar(fixture.target, "SELECT NAME FROM RESULT WHERE ID=1"));
		}
	}

	@Test
	void partialLoadCannotBeAppendedAgainAndCanResumeAfterExplicitCleanup() throws Exception {
		try (var fixture = new Fixture()) {
			var inserts = new java.util.concurrent.atomic.AtomicInteger();
			DataSource failing = (DataSource) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
						try {
							Object value = method.invoke(fixture.engine, args);
							if (!method.getName().equals("getConnection"))
								return value;
							var connection = (java.sql.Connection) value;
							return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
									new Class<?>[] { java.sql.Connection.class }, (p, operation, parameters) -> {
										if (operation.getName().equals("prepareStatement")
												&& parameters[0].toString().stripLeading().startsWith("INSERT")
												&& inserts.incrementAndGet() == 2)
											throw new java.sql.SQLException("Injected second-chunk failure");
										try {
											return operation.invoke(connection, parameters);
										} catch (java.lang.reflect.InvocationTargetException failure) {
											throw failure.getCause();
										}
									});
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			var failed = fixture.command(null);
			failed.setDataSource(failing);
			assertThrows(RuntimeException.class, failed::run);
			assertEquals(Status.FAILED, failed.getReport().step(Step.LOAD).status());
			assertEquals(Status.NOT_RUN, failed.getReport().step(Step.MODELS).status());
			assertEquals("1", fixture.scalar(fixture.engine, "SELECT count() FROM RAW"));
			var retry = fixture.command(failed.getReport().runId());
			assertThrows(RuntimeException.class, retry::run);
			assertEquals("1", fixture.scalar(fixture.engine, "SELECT count() FROM RAW"));
			fixture.execute(fixture.engine, "TRUNCATE TABLE RAW");
			assertEquals(Status.SUCCEEDED, fixture.run(retry.getReport().runId()).getReport().status());
			assertEquals("2", fixture.scalar(fixture.target, "SELECT count(*) FROM RESULT"));
		}
	}

	@Test
	void failedDataTestsRetainModelsAndResumeRebuildsThemWithoutReloading() throws Exception {
		try (var fixture = new Fixture()) {
			fixture.models(3);
			var failed = fixture.command(null);
			assertThrows(RuntimeException.class, failed::run);
			assertEquals(Status.FAILED, failed.getReport().step(Step.DATA_TESTS).status());
			assertEquals(Status.NOT_RUN, failed.getReport().step(Step.PUBLISH).status());
			assertTrue(failed.getReport().step(Step.MODELS).message().contains("published models remain"));
			assertFalse(failed.getReport().step(Step.MODELS).message().contains("Rolled back"));
			assertEquals("2", fixture.scalar(fixture.engine, "SELECT count() FROM RESULT"));
			assertTrue(Files.isRegularFile(Path.of(failed.getReport().step(Step.MODELS).resultFile())));
			fixture.models(2);
			var resumed = fixture.run(failed.getReport().runId());
			assertEquals(failed.getReport().runId(), resumed.getReport().step(Step.LOAD).carriedFrom());
			assertNull(resumed.getReport().step(Step.MODELS).carriedFrom());
			assertEquals("2", fixture.scalar(fixture.target, "SELECT count(*) FROM RESULT"));
		}
	}

	@Test
	void failedPublishCanResumeWithVerifiedModelsCarriedOver() throws Exception {
		try (var fixture = new Fixture()) {
			fixture.execute(fixture.target, "CREATE TABLE RESULT(ID INTEGER, NAME VARCHAR(20), AMOUNT DECIMAL(12,2))",
					"INSERT INTO RESULT VALUES(99,'old',9)");
			var failed = fixture.command(null);
			assertThrows(RuntimeException.class, failed::run);
			assertEquals(Status.SUCCEEDED, failed.getReport().step(Step.MODELS).status());
			assertEquals(Status.FAILED, failed.getReport().step(Step.PUBLISH).status());
			fixture.execute(fixture.target, "DELETE FROM RESULT");
			var resumed = fixture.run(failed.getReport().runId());
			for (var step : java.util.List.of(Step.LOAD, Step.MODELS, Step.DATA_TESTS))
				assertEquals(failed.getReport().runId(), resumed.getReport().step(step).carriedFrom());
			assertEquals(Status.SUCCEEDED, resumed.getReport().status());
			assertEquals("2", fixture.scalar(fixture.target, "SELECT count(*) FROM RESULT"));
		}
	}

	@Test
	void partialModelFailureRetainsPerModelEvidenceAndStopsTargetPublication() throws Exception {
		try (var fixture = new Fixture()) {
			String original = Files.readString(directory.resolve("models.yaml"));
			Files.writeString(directory.resolve("models.yaml"), original.replace("unitTests:", """
					  - name: broken
					    schema: %s
					    materialized: table
					    query: SELECT * FROM missing_pipeline_input
					  - name: later
					    schema: %s
					    materialized: table
					    query: SELECT 9 AS id
					unitTests:
					""".formatted(fixture.database, fixture.database)));
			var failed = fixture.command(null);
			assertThrows(RuntimeException.class, failed::run);
			assertEquals(Status.FAILED, failed.getReport().step(Step.MODELS).status());
			assertEquals(Status.NOT_RUN, failed.getReport().step(Step.PUBLISH).status());
			String result = Files.readString(Path.of(failed.getReport().step(Step.MODELS).resultFile()));
			for (String status : java.util.List.of("SUCCESS", "FAILED", "SKIPPED"))
				assertTrue(result.contains(status), result);
			assertFalse(result.contains("ROLLED_BACK"), result);
			assertTrue(failed.getReport().step(Step.MODELS).detail().contains("published: 1"));
			assertEquals("2", fixture.scalar(fixture.engine, "SELECT count() FROM RESULT"));
			Files.writeString(directory.resolve("models.yaml"), original);
			assertEquals(Status.SUCCEEDED, fixture.run(failed.getReport().runId()).getReport().status());
		}
	}

	private final class Fixture implements AutoCloseable {
		final String database = "sqlapp_test_pipeline_" + UUID.randomUUID().toString().replace("-", "");
		final org.hsqldb.jdbc.JDBCDataSource source = hsql();
		final org.hsqldb.jdbc.JDBCDataSource target = hsql();
		final DataSource engine;

		Fixture() throws Exception {
			try (var connection = DriverManager.getConnection(sourceUrl(), "default", "");
					var statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE " + database + " ENGINE=Atomic");
			}
			var credentials = new Properties();
			credentials.setProperty("user", "default");
			credentials.setProperty("password", "");
			engine = (DataSource) Class.forName("com.clickhouse.jdbc.ClickHouseDataSource")
					.getConstructor(String.class, Properties.class)
					.newInstance(sourceUrl().replace("/default", "/" + database), credentials);
			execute(source, "CREATE TABLE RAW(ID INTEGER, NAME VARCHAR(20), AMOUNT DECIMAL(12,2))",
					"INSERT INTO RAW VALUES(1,'日本語',123.45),(2,'',0.25)");
			Files.writeString(directory.resolve("load.yaml"), """
					formatVersion: 1
					source: src
					target: work
					sourceSchema: PUBLIC
					targetSchema: %s
					tables: [RAW]
					schemaMode: CREATE_MISSING
					createForeignKeys: false
					chunkSize: 1
					""".formatted(database));
			Files.writeString(directory.resolve("publish.yaml"), """
					formatVersion: 1
					source: work
					target: dst
					sourceSchema: %s
					targetSchema: PUBLIC
					tables: [RESULT]
					schemaMode: CREATE_MISSING
					""".formatted(database));
			Files.writeString(directory.resolve("pipeline.yaml"),
					"formatVersion: 1\nload: load.yaml\nmodels: models.yaml\npublish: publish.yaml\n");
			models(2);
		}

		void models(int minimum) throws Exception {
			Files.writeString(directory.resolve("models.yaml"), """
					sources:
					  - {name: raw, schema: %s, table: RAW}
					models:
					  - name: RESULT
					    schema: %s
					    materialized: table
					    columns:
					      - {name: ID, type: INT}
					      - {name: NAME, type: VARCHAR(20), notNull: true}
					      - {name: AMOUNT, type: 'DECIMAL(12,2)'}
					    primaryKey: [ID]
					    query: SELECT ID, NAME, AMOUNT FROM /*$source('raw')*/raw
					    dataTests:
					      - rowCount: {min: %d}
					unitTests:
					  - name: raw-fixture
					    model: RESULT
					    given:
					      raw:
					        sql: SELECT toInt32(1) AS ID, '日本語' AS NAME, toDecimal128('123.45',2) AS AMOUNT
					    expect:
					      rows: [[1, '日本語', '123.45']]
					""".formatted(database, database, minimum));
		}

		RunMigrationPipelineCommand command(String resume) throws Exception {
			var command = new RunMigrationPipelineCommand();
			command.setConfigurationFile(directory.resolve("pipeline.yaml").toFile());
			command.setWorkspaceDirectory(directory.resolve("runs").toFile());
			command.setSourceDataSource(source);
			command.setDataSource(engine);
			command.setTargetDataSource(target);
			command.setCloseDataSource(false);
			command.setResumeRun(resume);
			command.setExpectedConfigurationFingerprint(command.validateInputs().fingerprint());
			command.setAllowExecution(true);
			return command;
		}

		RunMigrationPipelineCommand run(String resume) throws Exception {
			var command = command(resume);
			command.run();
			return command;
		}

		void execute(DataSource source, String... sql) throws Exception {
			try (var connection = source.getConnection(); var statement = connection.createStatement()) {
				for (String text : sql)
					statement.execute(text);
			}
		}

		String scalar(DataSource source, String sql) throws Exception {
			try (var connection = source.getConnection();
					var statement = connection.createStatement();
					var result = statement.executeQuery(sql)) {
				assertTrue(result.next());
				return result.getString(1);
			}
		}

		@Override
		public void close() throws Exception {
			try {
				execute(engine, "DROP DATABASE " + database + " SYNC");
			} finally {
				try {
					execute(source, "SHUTDOWN");
				} finally {
					execute(target, "SHUTDOWN");
				}
			}
		}
	}

	private org.hsqldb.jdbc.JDBCDataSource hsql() {
		var source = new org.hsqldb.jdbc.JDBCDataSource();
		source.setUrl("jdbc:hsqldb:mem:pipeline_" + UUID.randomUUID());
		source.setUser("SA");
		source.setPassword("");
		return source;
	}
}
