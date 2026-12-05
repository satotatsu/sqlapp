/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand;
import com.sqlapp.data.db.command.migration.model.MigrationModelRunner;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;
import com.sqlapp.data.schemas.migration.MigrationModelSource;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

/** Uses only explicitly authorized disposable servers and random databases. */
class ClickHouseModelIntegrationTest extends ClickHouseDockerTestSupport {
	@Test
	void explicitReferencesAllowSqlOutsideSchemaDependencyParser() throws Exception {
		withDatabase((connection, database) -> {
			var source = table("ref_input", database, "SELECT toInt32(1) AS id");
			var queries = List.of(
					"WITH x -> x + 1 AS increment SELECT increment(id) AS id FROM /*$ref('ref_input')*/unused",
					"SELECT (SELECT max(id) + 1 FROM /*$ref('ref_input')*/unused) AS id",
					"WITH outer_cte AS (WITH inner_cte AS (SELECT id FROM /*$ref('ref_input')*/unused) SELECT id FROM inner_cte) SELECT id + 1 AS id FROM outer_cte",
					"WITH RECURSIVE numbers AS (SELECT id FROM /*$ref('ref_input')*/unused UNION ALL SELECT id + 1 FROM numbers WHERE id < 2) SELECT max(id) AS id FROM numbers");
			for (int i = 0; i < queries.size(); i++) {
				var model = table("ref_result_" + i, database, queries.get(i));
				// Declare the consumer first: only the ref marker determines build order.
				var plan = MigrationModelPlan.of(List.of(model, source), List.of());
				assertEquals(List.of(source.name(), model.name()),
						plan.models().stream().map(MigrationModel::name).toList());
				var result = MigrationModelRunner.run(connection, plan);
				assertTrue(result.isSuccess(), result.models().toString());
				assertEquals("2", scalar(connection, "SELECT id FROM " + database + "." + model.name()));
			}
		});
	}

	@Test
	void lostExchangeResponseRetainsTheOldModelUnderItsStageName() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = table("stable", database, "SELECT toInt32(1) AS id");
			executor.materialize(connection, model, model.sql());
			var replacement = table("stable", database, "SELECT toInt32(2) AS id");
			var failure = assertThrows(
					com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseModelPublicationException.class,
					() -> executor.materialize(publicationFault(connection, "EXCHANGE TABLES", true), replacement,
							replacement.sql()));
			assertEquals("UNCERTAIN", failure.details().state().name());
			assertEquals(failure.details().replacementUuid(), scalar(connection,
					"SELECT toString(uuid) FROM system.tables WHERE database='" + database + "' AND name='stable'"));
			assertFalse(executor.describeFailure(failure).contains("secret row value"));
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".stable"));
			String retained = scalar(connection, "SELECT name FROM system.tables WHERE database='" + database
					+ "' AND startsWith(name,'_sqlapp_model_')");
			assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".`" + retained + "`"));
			assertEquals(failure.details().originalTargetUuid(),
					scalar(connection, "SELECT toString(uuid) FROM system.tables WHERE database='" + database
							+ "' AND name='" + retained + "'"));
		});
	}

	@Test
	void failedExchangeBeforeExecutionRetainsCandidateAndSafeRunnerEvidence() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = table("stable", database, "SELECT toInt32(1) AS id");
			executor.materialize(connection, model, model.sql());
			var replacement = table("stable", database, "SELECT toInt32(2) AS id");
			var result = MigrationModelRunner.run(publicationFault(connection, "EXCHANGE TABLES", false),
					MigrationModelPlan.of(List.of(replacement), List.of()));
			assertFalse(result.isSuccess());
			assertFalse(result.transactional());
			String message = result.failures().getFirst().message();
			assertTrue(message.contains("UNCERTAIN"), message);
			assertTrue(message.contains("originalTargetUuid="), message);
			assertTrue(message.contains("_sqlapp_model_"), message);
			assertFalse(message.contains("secret row value"), message);
			assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".stable"));
			String retained = scalar(connection, "SELECT name FROM system.tables WHERE database='" + database
					+ "' AND startsWith(name,'_sqlapp_model_')");
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".`" + retained + "`"));
			assertTrue(MigrationModelRunner.run(connection, MigrationModelPlan.of(List.of(replacement), List.of()))
					.isSuccess());
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".stable"));
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".`" + retained + "`"));
		});
	}

	@Test
	void lostRenameResponseReportsTheNewTargetAndRetainedBuildStage() throws Exception {
		withDatabase((connection, database) -> {
			var model = new MigrationModel("new_model", database, "SELECT toInt32(2) AS id",
					MigrationModel.Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true)), List.of("id"));
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var failure = assertThrows(
					com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseModelPublicationException.class,
					() -> executor.materialize(publicationFault(connection, "RENAME TABLE", true), model, model.sql()));
			assertEquals("UNCERTAIN", failure.details().state().name());
			assertNull(failure.details().originalTargetUuid());
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".new_model"));
			assertEquals(failure.details().replacementUuid(), scalar(connection,
					"SELECT toString(uuid) FROM system.tables WHERE database='" + database + "' AND name='new_model'"));
			assertEquals("1", scalar(connection, "SELECT count() FROM system.tables WHERE database='" + database
					+ "' AND startsWith(name,'_sqlapp_model_')"));
		});
	}

	@Test
	void confirmedPublicationWithFailedCleanupKeepsTheOldModelAndDistinctStatus() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var original = table("stable", database, "SELECT toInt32(1) AS id");
			executor.materialize(connection, original, original.sql());
			var replacement = table("stable", database, "SELECT toInt32(2) AS id");
			var failure = assertThrows(
					com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseModelPublicationException.class,
					() -> executor.materialize(publicationFault(connection, "DROP TABLE", false), replacement,
							replacement.sql()));
			assertEquals("PUBLISHED_CLEANUP_FAILED", failure.details().state().name());
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".stable"));
			var stage = failure.details().retainedStages().getFirst();
			assertEquals(failure.details().originalTargetUuid(), stage.observedUuid());
			assertEquals("1", scalar(connection, "SELECT id FROM " + stage.name()));
		});
	}

	@Test
	void unacknowledgedStageCreationIsNotDeletedWithoutKnownOwnership() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = table("new_model", database, "SELECT toInt32(2) AS id");
			var failure = assertThrows(
					com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseModelPublicationException.class,
					() -> executor.materialize(publicationFault(connection, "CREATE TABLE", true), model, model.sql()));
			assertEquals("NOT_PUBLISHED_RETAINED", failure.details().state().name());
			assertNull(failure.details().replacementUuid());
			assertNull(failure.details().publishingStage());
			var stage = failure.details().retainedStages().getFirst();
			assertNull(stage.createdUuid());
			assertNotNull(stage.observedUuid());
			assertEquals("2", scalar(connection, "SELECT id FROM " + stage.name()));
			assertEquals("0", scalar(connection,
					"SELECT count() FROM system.tables WHERE database='" + database + "' AND name='new_model'"));
		});
	}

	private Connection publicationFault(Connection connection, String prefix, boolean after) {
		return (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					try {
						Object result = method.invoke(connection, args);
						if (!method.getName().equals("prepareStatement") || !args[0].toString().startsWith(prefix))
							return result;
						return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { java.sql.PreparedStatement.class }, (p, operation, parameters) -> {
									try {
										if (!after && operation.getName().equals("execute"))
											throw new java.sql.SQLException("Injected secret row value", "08006");
										Object answer = operation.invoke(result, parameters);
										if (after && operation.getName().equals("execute"))
											throw new java.sql.SQLException("Injected secret row value", "08006");
										return answer;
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
	void lostViewExchangeResponseKeepsBothViewDefinitionsAvailable() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var original = new MigrationModel("stable_view", database, "SELECT toInt32(1) AS id",
					MigrationModel.Materialization.VIEW, Map.of());
			executor.materialize(connection, original, original.sql());
			var replacement = new MigrationModel("stable_view", database, "SELECT toInt32(2) AS id",
					MigrationModel.Materialization.VIEW, Map.of());
			var failure = assertThrows(
					com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseModelPublicationException.class,
					() -> executor.materialize(publicationFault(connection, "EXCHANGE TABLES", true), replacement,
							replacement.sql()));
			assertEquals("UNCERTAIN", failure.details().state().name());
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".stable_view"));
			assertEquals("1", scalar(connection, "SELECT id FROM " + failure.details().publishingStage()));
		});
	}

	@Test
	void targetUuidAndDdlDriftDuringBuildAreRejectedBeforePublication() throws Exception {
		for (boolean replace : List.of(true, false))
			withDatabase((connection, database) -> {
				var executor = MigrationModelExecutorResolver.resolve(connection);
				var original = table("stable", database, "SELECT toInt32(1) AS id");
				executor.materialize(connection, original, original.sql());
				var fired = new java.util.concurrent.atomic.AtomicBoolean();
				var changed = afterDdl(connection, "CREATE TABLE ", sql -> {
					if (!fired.compareAndSet(false, true))
						return;
					try (var statement = connection.createStatement()) {
						if (replace) {
							statement.execute("DROP TABLE " + database + ".stable SYNC");
							statement.execute(
									"CREATE TABLE " + database + ".stable(id Int32) ENGINE=MergeTree ORDER BY tuple()");
							statement.execute("INSERT INTO " + database + ".stable VALUES(99)");
						} else
							statement.execute("ALTER TABLE " + database + ".stable ADD COLUMN marker UInt8 DEFAULT 9");
					}
				});
				var replacement = table("stable", database, "SELECT toInt32(2) AS id");
				var result = MigrationModelRunner.run(changed, MigrationModelPlan.of(List.of(replacement), List.of()));
				assertFalse(result.isSuccess());
				assertTrue(result.failures().getFirst().message().contains("target identity or structure changed"));
				assertEquals(replace ? "99" : "1", scalar(connection, "SELECT id FROM " + database + ".stable"));
				assertEquals("0", scalar(connection, "SELECT count() FROM system.tables WHERE database='" + database
						+ "' AND startsWith(name,'_sqlapp_model_')"));
			});
	}

	@Test
	void cleanupRefusesAStageNameWhoseUuidWasReplaced() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var original = table("stable", database, "SELECT toInt32(1) AS id");
			executor.materialize(connection, original, original.sql());
			var stage = new java.util.concurrent.atomic.AtomicReference<String>();
			var mutation = new java.util.concurrent.atomic.AtomicBoolean();
			var observed = afterDdl(connection, "EXCHANGE TABLES ",
					sql -> stage.set(sql.substring("EXCHANGE TABLES ".length(), sql.indexOf(" AND "))));
			var guarded = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (proxy, method, args) -> {
						if (method.getName().equals("prepareStatement")
								&& args[0].toString().startsWith("SELECT name,toString(uuid)")
								&& args[0].toString().contains("name IN (?)") && stage.get() != null
								&& mutation.compareAndSet(false, true)) {
							try (var statement = connection.createStatement()) {
								statement.execute("DROP TABLE " + stage.get() + " SYNC");
								statement.execute(
										"CREATE TABLE " + stage.get() + "(id Int32) ENGINE=MergeTree ORDER BY tuple()");
								statement.execute("INSERT INTO " + stage.get() + " VALUES(99)");
							}
						}
						try {
							return method.invoke(observed, args);
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			var replacement = table("stable", database, "SELECT toInt32(2) AS id");
			var failure = assertThrows(
					com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseModelPublicationException.class,
					() -> executor.materialize(guarded, replacement, replacement.sql()));
			assertEquals("PUBLISHED_CLEANUP_FAILED", failure.details().state().name());
			assertTrue(mutation.get());
			assertEquals("99", scalar(connection, "SELECT id FROM " + stage.get()));
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".stable"));
			assertNotEquals(failure.details().originalTargetUuid(),
					failure.details().retainedStages().getFirst().observedUuid());
		});
	}

	private interface DdlAction {
		void run(String sql) throws Exception;
	}

	@Test
	void failedPostPublicationInspectionAlsoKeepsTheOldStage() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var original = table("stable", database, "SELECT toInt32(1) AS id");
			executor.materialize(connection, original, original.sql());
			var exchanged = new java.util.concurrent.atomic.AtomicBoolean();
			var observed = afterDdl(connection, "EXCHANGE TABLES ", sql -> exchanged.set(true));
			var disconnected = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (proxy, method, args) -> {
						if (exchanged.get() && method.getName().equals("prepareStatement")
								&& args[0].toString().startsWith("SELECT name,toString(uuid)"))
							throw new java.sql.SQLException("Lost post-publication metadata connection", "08006");
						try {
							return method.invoke(observed, args);
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			var replacement = table("stable", database, "SELECT toInt32(2) AS id");
			var failure = assertThrows(
					com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseModelPublicationException.class,
					() -> executor.materialize(disconnected, replacement, replacement.sql()));
			assertEquals("UNCERTAIN", failure.details().state().name());
			assertEquals("08006", failure.getSQLState());
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".stable"));
			assertEquals("1", scalar(connection, "SELECT id FROM " + failure.details().publishingStage()));
		});
	}

	@Test
	void incrementalExchangeUncertaintyKeepsOldRowsAndEveryRecoveryStage() throws Exception {
		withDatabase((connection, database) -> {
			try (var statement = connection.createStatement()) {
				statement.execute(
						"CREATE TABLE " + database + ".delta(id Int32,value Int32) ENGINE=MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + database + ".delta VALUES(1,10)");
				var model = new MigrationModel("merged_fault", database, "SELECT id,value FROM " + database + ".delta",
						MigrationModel.Materialization.INCREMENTAL, Map.of(),
						List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
								new MigrationModelColumn("value", DataType.INT, null, null, false)),
						List.of("id"));
				assertTrue(MigrationModelRunner.run(connection, MigrationModelPlan.of(List.of(model), List.of()))
						.isSuccess());
				var executor = MigrationModelExecutorResolver.resolve(connection);
				var state = executor.incrementalState(connection, model);
				statement.execute("TRUNCATE TABLE " + database + ".delta");
				statement.execute("INSERT INTO " + database + ".delta VALUES(1,11),(2,20)");
				var failure = assertThrows(
						com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseModelPublicationException.class,
						() -> executor.materializeIncremental(publicationFault(connection, "EXCHANGE TABLES", true),
								model, model.sql(), true, state.fingerprint()));
				assertEquals("UNCERTAIN", failure.details().state().name());
				assertEquals(3, failure.details().retainedStages().size());
				assertEquals("11", scalar(connection, "SELECT value FROM " + database + ".merged_fault WHERE id=1"));
				assertEquals("10",
						scalar(connection, "SELECT value FROM " + failure.details().publishingStage() + " WHERE id=1"));
				assertEquals(state.fingerprint(), executor.incrementalState(connection, model).fingerprint());
				executor.materializeIncremental(connection, model, model.sql(), true, state.fingerprint());
				assertEquals("2", scalar(connection, "SELECT count() FROM " + database + ".merged_fault"));
				assertEquals("3", scalar(connection, "SELECT count() FROM system.tables WHERE database='" + database
						+ "' AND startsWith(name,'_sqlapp_model_')"));
			}
		});
	}

	private Connection afterDdl(Connection connection, String prefix, DdlAction action) {
		return (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					try {
						Object result = method.invoke(connection, args);
						if (!method.getName().equals("prepareStatement") || !args[0].toString().startsWith(prefix))
							return result;
						String sql = args[0].toString();
						return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { java.sql.PreparedStatement.class }, (p, operation, parameters) -> {
									try {
										Object answer = operation.invoke(result, parameters);
										if (operation.getName().equals("execute"))
											action.run(sql);
										return answer;
									} catch (java.lang.reflect.InvocationTargetException failure) {
										throw failure.getCause();
									}
								});
					} catch (java.lang.reflect.InvocationTargetException failure) {
						throw failure.getCause();
					}
				});
	}

	@TempDir
	Path directory;

	@Test
	void declaredModelOutputsPublishWithTheirCharacterAndDecimalContracts() throws Exception {
		withDatabase((connection, database) -> {
			Path config = directory.resolve("publish-model.yaml"), mapping = directory.resolve("model-types.yaml");
			Files.writeString(config, """
					models:
					  - name: PUBLISHED
					    schema: %s
					    materialized: table
					    columns:
					      - {name: ID, type: INT}
					      - {name: NAME, type: VARCHAR(20), notNull: true}
					      - {name: AMOUNT, type: 'DECIMAL(12,2)'}
					    primaryKey: [ID]
					    query: SELECT toInt32(1) AS ID, '日本語' AS NAME, toDecimal128('123.45',2) AS AMOUNT
					""".formatted(database));
			var models = command(config, directory.resolve("state.json"));
			models.setCloseDataSource(false);
			models.setTargetMappingFile(mapping.toFile());
			models.run();
			try (var target = new com.zaxxer.hikari.HikariDataSource()) {
				target.setJdbcUrl("jdbc:hsqldb:mem:clickhouse_model_" + UUID.randomUUID());
				target.setUsername("SA");
				target.setPassword("");
				target.setMaximumPoolSize(2);
				try {
					Path job = Files.writeString(directory.resolve("publish.yaml"), """
							formatVersion: 1
							source: work
							target: dst
							sourceSchema: %s
							targetSchema: PUBLIC
							tables: [PUBLISHED]
							schemaMode: CREATE_MISSING
							mappingFile: model-types.yaml
							""".formatted(database));
					var transfer = new com.sqlapp.data.db.command.migration.transfer.TransferDatabaseCommand();
					transfer.setConfigurationFile(job.toFile());
					transfer.setWorkspaceDirectory(directory.resolve("publish-run").toFile());
					transfer.setSourceDataSource(models.getDataSource());
					transfer.setDataSource(target);
					transfer.setCloseDataSource(false);
					transfer.setAllowExecution(true);
					transfer.setExpectedConfigurationFingerprint(
							new com.sqlapp.data.db.command.migration.transfer.TransferJobConfigurationIO().read(job)
									.fingerprint());
					transfer.run();
					assertTrue(transfer.getResult().verificationResult().isMatch());
					try (var destination = target.getConnection()) {
						assertEquals("日本語", scalar(destination, "SELECT NAME FROM PUBLISHED"));
						assertEquals("123.45", scalar(destination, "SELECT AMOUNT FROM PUBLISHED"));
					}
				} finally {
					try (var destination = target.getConnection(); var statement = destination.createStatement()) {
						statement.execute("SHUTDOWN");
					}
				}
			}
		});
	}

	@Test
	void modelParametersKeepWideNumericValuesAndTypes() throws Exception {
		withDatabase((connection, database) -> {
			var amount = new java.math.BigDecimal("123456789012345678901234567890.12345678901234567890");
			var large = java.math.BigInteger.ONE.shiftLeft(256).subtract(java.math.BigInteger.ONE);
			var model = new MigrationModel("parameters", database,
					"SELECT /*amount*/0 AS amount, toString(/*large*/0) AS large, toTypeName(/*large*/0) AS large_type, hex(/*binary*/'') AS binary_hex, '?' AS question -- ?\n",
					MigrationModel.Materialization.TABLE,
					Map.of("amount", amount, "large", large, "binary", new byte[] { 0, (byte) 255, 32 }));
			MigrationModelExecutorResolver.resolve(connection).materialize(connection, model, model.sql());
			var unit = new com.sqlapp.data.schemas.migration.MigrationModelUnitTest("parameter-unit", model.name(),
					Map.of(), List.of(List.of(amount.toPlainString(), large.toString(), "UInt256", "00FF20", "?")),
					true);
			assertTrue(MigrationModelRunner
					.test(connection, MigrationModelPlan.of(List.of(model), List.of()), List.of(unit)).getFirst()
					.match());
			try (var statement = connection.createStatement();
					var rs = statement.executeQuery(
							"SELECT toString(amount),toTypeName(amount),question,large,large_type,binary_hex FROM "
									+ database + ".parameters")) {
				assertTrue(rs.next());
				assertEquals(0, amount.compareTo(new java.math.BigDecimal(rs.getString(1))));
				assertTrue(rs.getString(2).startsWith("Decimal("), rs.getString(2));
				assertEquals("?", rs.getString(3));
				assertEquals(large.toString(), rs.getString(4));
				assertEquals("UInt256", rs.getString(5));
				assertEquals("00FF20", rs.getString(6));
			}
		});
	}

	@Test
	void incrementalModelsMergeCompositeKeysAndRetryWithoutDuplicatingRows() throws Exception {
		withDatabase((connection, database) -> {
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + database
						+ ".delta (id Int32, region String, value Int32) ENGINE=MergeTree ORDER BY tuple()");
				statement.execute("INSERT INTO " + database + ".delta VALUES (1,'JP',10),(2,'US',20)");
			}
			var model = new MigrationModel("merged", database,
					"SELECT id, region, value FROM /*$source('delta')*/delta",
					MigrationModel.Materialization.INCREMENTAL, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("region", DataType.VARCHAR, 3L, null, true),
							new MigrationModelColumn("value", DataType.INT, null, null, false)),
					List.of("ID", "REGION"));
			var plan = MigrationModelPlan.of(List.of(model),
					List.of(MigrationModelSource.table("delta", database, "delta")));
			assertTrue(MigrationModelRunner.run(connection, plan).isSuccess());
			try (var statement = connection.createStatement()) {
				statement.execute(
						"ALTER TABLE " + database + ".merged ADD INDEX by_value value TYPE minmax GRANULARITY 1");
				statement.execute(
						"ALTER TABLE " + database + ".merged ADD PROJECTION p (SELECT id,region,value ORDER BY id)");
				statement.execute("TRUNCATE TABLE " + database + ".delta");
				statement.execute("INSERT INTO " + database + ".delta VALUES (1,'JP',15),(3,'JP',30)");
			}
			for (int retry = 0; retry < 2; retry++) {
				var result = MigrationModelRunner.run(connection, plan);
				assertTrue(result.isSuccess(), result.models().toString());
				assertEquals("3", scalar(connection, "SELECT count() FROM " + database + ".merged"));
				assertEquals("65", scalar(connection, "SELECT sum(value) FROM " + database + ".merged"));
			}
			assertEquals("1", scalar(connection, "SELECT count() FROM system.data_skipping_indices WHERE database='"
					+ database + "' AND table='merged' AND name='by_value'"));
			String ddl = scalar(connection,
					"SELECT create_table_query FROM system.tables WHERE database='" + database + "' AND name='merged'");
			assertTrue(com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseDdlParser.projections(ddl).stream()
					.anyMatch(projection -> projection.name().equals("p")));
			String fingerprint = plan.lineageFingerprint(model.name());
			assertEquals(fingerprint, MigrationModelExecutorResolver.resolve(connection)
					.incrementalState(connection, model).fingerprint());
			try (var statement = connection.createStatement()) {
				statement.execute("TRUNCATE TABLE " + database + ".delta");
			}
			assertTrue(MigrationModelRunner.run(connection, plan).isSuccess());
			assertEquals("3", scalar(connection, "SELECT count() FROM " + database + ".merged"));
			try (var statement = connection.createStatement()) {
				statement.execute("INSERT INTO " + database + ".delta VALUES (1,'JP',100),(1,'JP',200)");
			}
			assertFalse(MigrationModelRunner.run(connection, plan).isSuccess());
			assertEquals("65", scalar(connection, "SELECT sum(value) FROM " + database + ".merged"));
			assertEquals(fingerprint, MigrationModelExecutorResolver.resolve(connection)
					.incrementalState(connection, model).fingerprint());
			try (var statement = connection.createStatement()) {
				statement.execute("TRUNCATE TABLE " + database + ".delta");
				statement.execute("INSERT INTO " + database + ".delta VALUES (4,'JP',40)");
				statement.execute("INSERT INTO " + database + ".merged VALUES (1,'JP',100)");
			}
			assertFalse(MigrationModelRunner.run(connection, plan).isSuccess(),
					"Existing duplicate keys must not be carried into a new publication");
			assertEquals("4", scalar(connection, "SELECT count() FROM " + database + ".merged"));
		});
	}

	@Test
	void incrementalSelfReferencesAndFullRefreshKeepLineageWithThePublishedRows() throws Exception {
		withDatabase((connection, database) -> {
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + database
						+ ".events (id Int32, value Int32, updated Int64) ENGINE=MergeTree ORDER BY tuple()");
				statement.execute("INSERT INTO " + database + ".events VALUES (1,10,1),(2,20,2)");
			}
			String sql = """
					SELECT e.id AS id, argMax(e.value,e.updated) * /*factor*/1 AS value, max(e.updated) AS updated
					FROM /*$source('events')*/events AS e
					/*if isIncremental*/
					WHERE e.updated > (SELECT coalesce(max(m.updated),toInt64(0)) FROM /*$ref('current_events')*/current_events AS m)
					/*end*/
					GROUP BY e.id
					""";
			var columns = List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
					new MigrationModelColumn("value", DataType.INT, null, null, false),
					new MigrationModelColumn("updated", DataType.BIGINT, null, null, true));
			var model = new MigrationModel("current_events", database, sql, MigrationModel.Materialization.INCREMENTAL,
					Map.of("factor", 1), columns, List.of("id"));
			var sources = List.of(MigrationModelSource.table("events", database, "events"));
			var plan = MigrationModelPlan.of(List.of(model), sources);
			var first = MigrationModelRunner.run(connection, plan);
			assertTrue(first.isSuccess(), first.models().toString());
			try (var statement = connection.createStatement()) {
				statement.execute("INSERT INTO " + database + ".events VALUES (1,15,3),(3,30,4)");
			}
			var second = MigrationModelRunner.run(connection, plan);
			assertTrue(second.isSuccess(), second.models().toString());
			assertEquals("65", scalar(connection, "SELECT sum(value) FROM " + database + ".current_events"));
			var changed = new MigrationModel(model.name(), database, sql, model.materialization(), Map.of("factor", 2),
					columns, model.primaryKey());
			var changedPlan = MigrationModelPlan.of(List.of(changed), sources);
			assertThrows(IllegalStateException.class, () -> MigrationModelRunner.run(connection, changedPlan));
			assertEquals("65", scalar(connection, "SELECT sum(value) FROM " + database + ".current_events"));
			var refreshed = MigrationModelRunner.run(connection, changedPlan, changedPlan.models(),
					new MigrationModelRunner.Options(true, List.of()));
			assertTrue(refreshed.isSuccess(), refreshed.models().toString());
			assertEquals("130", scalar(connection, "SELECT sum(value) FROM " + database + ".current_events"));
			assertEquals(changedPlan.lineageFingerprint(changed.name()), MigrationModelExecutorResolver
					.resolve(connection).incrementalState(connection, changed).fingerprint());
			try (var statement = connection.createStatement()) {
				statement.execute("TRUNCATE TABLE " + database + ".events");
			}
			assertTrue(MigrationModelRunner.run(connection, changedPlan, changedPlan.models(),
					new MigrationModelRunner.Options(true, List.of())).isSuccess());
			assertEquals("0", scalar(connection, "SELECT count() FROM " + database + ".current_events"));
		});
	}

	@Test
	void declaredBinaryColumnsPreserveFixedStringPaddingAndInvalidUtf8() throws Exception {
		withDatabase((connection, database) -> {
			String sql = "SELECT toFixedString(unhex('410000'),3) AS padded, toFixedString(unhex('00FF20'),3) AS invalid";
			var model = new MigrationModel("binary_model", database, sql, MigrationModel.Materialization.TABLE,
					Map.of(), List.of(new MigrationModelColumn("padded", DataType.VARBINARY, 3L, null, false),
							new MigrationModelColumn("invalid", DataType.VARBINARY, 3L, null, false)),
					List.of());
			assertTrue(
					MigrationModelRunner.run(connection, MigrationModelPlan.of(List.of(model), List.of())).isSuccess());
			assertEquals("410000", scalar(connection, "SELECT hex(padded) FROM " + database + ".binary_model"));
			assertEquals("00FF20", scalar(connection, "SELECT hex(invalid) FROM " + database + ".binary_model"));
		});
	}

	@Test
	void specialMergeTreeEnginesAreNotSilentlyReplacedByPlainMergeTree() throws Exception {
		withDatabase((connection, database) -> {
			try (var statement = connection.createStatement()) {
				statement.execute(
						"CREATE TABLE " + database + ".special (id Int32) ENGINE=ReplacingMergeTree ORDER BY id");
				statement.execute("INSERT INTO " + database + ".special VALUES (42)");
			}
			var plan = MigrationModelPlan.of(
					List.of(table("earlier", database, "SELECT 1 AS id"), table("special", database, "SELECT 2 AS id")),
					List.of());
			assertThrows(IllegalArgumentException.class, () -> MigrationModelRunner.run(connection, plan));
			assertEquals("42", scalar(connection, "SELECT id FROM " + database + ".special"));
			assertEquals("0", scalar(connection,
					"SELECT count() FROM system.tables WHERE database='" + database + "' AND name='earlier'"));
		});
	}

	@Test
	void fixturesPreserveEscapesMaximumIntegersAndDecimalPrecision() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var integer = java.math.BigInteger.ONE.shiftLeft(256).subtract(java.math.BigInteger.ONE);
			var decimal = new java.math.BigDecimal("123456789012345678901234567890.12345678901234567890");
			String fixture = executor.fixtureRelation(
					new com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture(List.of("s", "n", "d"),
							List.of(List.of("a'\\b", integer, decimal)), null));
			try (var statement = connection.createStatement();
					var rs = statement
							.executeQuery("SELECT hex(s),toString(n),toString(d),toTypeName(d) FROM " + fixture)) {
				assertTrue(rs.next());
				assertEquals("61275C62", rs.getString(1));
				assertEquals(integer.toString(), rs.getString(2));
				assertEquals(0, decimal.compareTo(new java.math.BigDecimal(rs.getString(3))));
				assertEquals("Decimal(76,20)", rs.getString(4).replace(" ", ""));
			}
			String empty = executor
					.fixtureRelation(new com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture(List.of("s"),
							List.of(), null));
			assertEquals("0", scalar(connection, "SELECT count() FROM " + empty));
		});
	}

	@Test
	void tableSelectRunsOnceEvenWithDeclaredColumnValidation() throws Exception {
		withDatabase((connection, database) -> {
			var count = new java.util.concurrent.atomic.AtomicInteger();
			Connection recording = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (proxy, method, args) -> {
						if (method.getName().equals("prepareStatement") && args[0].toString().contains("rand64()"))
							count.incrementAndGet();
						try {
							return method.invoke(connection, args);
						} catch (java.lang.reflect.InvocationTargetException e) {
							throw e.getCause();
						}
					});
			var model = new MigrationModel("once_only", database, "SELECT rand64() AS id",
					MigrationModel.Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.UBIGINT, null, null, true)), List.of("id"));
			assertTrue(
					MigrationModelRunner.run(recording, MigrationModelPlan.of(List.of(model), List.of())).isSuccess());
			assertEquals(1, count.get());
		});
	}

	@Test
	void nontransactionalPipelineRejectsTransactionalLoadBeforeAnyMutation() throws Exception {
		withDatabase((connection, database) -> {
			Files.writeString(directory.resolve("models.yaml"),
					"models:\n  - name: guarded\n    schema: " + database + "\n    query: SELECT 1 AS id\n");
			Files.writeString(directory.resolve("publish.yaml"),
					"formatVersion: 1\nsource: work\ntarget: dst\ntables: [guarded]\nschemaMode: CREATE_MISSING\n");
			Files.writeString(directory.resolve("pipeline.yaml"),
					"formatVersion: 1\nload: load.yaml\nmodels: models.yaml\npublish: publish.yaml\n");
			Files.writeString(directory.resolve("load.yaml"),
					"formatVersion: 1\nsource: src\ntarget: work\ntables: [raw]\ntargetPreparation: STAGED_REPLACE\nschemaMode: CREATE_MISSING\n");
			var models = command(directory.resolve("models.yaml"), directory.resolve("state.json"));
			var pipeline = new com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand();
			pipeline.setConfigurationFile(directory.resolve("pipeline.yaml").toFile());
			pipeline.setDataSource(models.getDataSource());
			pipeline.setSourceDataSource(models.getDataSource());
			pipeline.setTargetDataSource(models.getDataSource());
			pipeline.setWorkspaceDirectory(directory.resolve("runs").toFile());
			pipeline.setExpectedConfigurationFingerprint(pipeline.validateInputs().fingerprint());
			pipeline.setAllowExecution(true);
			Exception failure = assertThrows(Exception.class, pipeline::run);
			assertTrue(failure.getMessage().contains("only REQUIRE_EMPTY or TABLE_REPLACE LOAD"), failure.getMessage());
			assertFalse(Files.exists(directory.resolve("runs")));
			assertEquals("0", scalar(connection,
					"SELECT count() FROM system.tables WHERE database='" + database + "' AND name='guarded'"));
		});
	}

	@Test
	void nonAtomicDatabasesAreRejectedBeforePublication() throws Exception {
		withDatabase((connection, database) -> {
			String ordinary = database + "_ordinary";
			Properties setup = credentials();
			setup.setProperty("clickhouse_setting_allow_deprecated_database_ordinary", "1");
			try (var setupConnection = DriverManager.getConnection(url(), setup);
					var statement = setupConnection.createStatement()) {
				statement.execute("CREATE DATABASE " + ordinary + " ENGINE=Ordinary");
				try {
					Exception failure = assertThrows(IllegalArgumentException.class, () -> MigrationModelRunner.run(
							connection,
							MigrationModelPlan.of(List.of(table("blocked", ordinary, "SELECT 1 AS id")), List.of())));
					assertTrue(failure.getMessage().contains("Atomic database"));
					assertEquals("0",
							scalar(connection, "SELECT count() FROM system.tables WHERE database='" + ordinary + "'"));
				} finally {
					statement.execute("DROP DATABASE " + ordinary + " SYNC");
				}
			}
		});
	}

	@Test
	void unqualifiedModelsUseTheConnectionDatabase() throws Exception {
		withDatabase((connection, database) -> {
			String scoped = url().substring(0, url().lastIndexOf('/') + 1) + database;
			try (var local = DriverManager.getConnection(scoped, credentials())) {
				var model = new MigrationModel("unqualified", "SELECT toInt64(17) AS id",
						MigrationModel.Materialization.TABLE);
				assertTrue(
						MigrationModelRunner.run(local, MigrationModelPlan.of(List.of(model), List.of())).isSuccess());
				assertEquals("17", scalar(connection, "SELECT id FROM " + database + ".unqualified"));
			}
		});
	}

	@Test
	void yamlCommandBuildsTestsReplacesAndSelectsModifiedModels() throws Exception {
		withDatabase((connection, database) -> {
			try (var statement = connection.createStatement()) {
				statement.execute(
						"CREATE TABLE " + database + ".raw (id Int32, name String) ENGINE=MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + database + ".raw VALUES (1,'日本語')");
			}
			String yaml = """
					sources:
					  - name: raw
					    table: %s.raw
					models:
					  - name: result
					    schema: %s
					    materialized: table
					    query: SELECT id, label FROM /*$ref('normalized')*/normalized
					    columns:
					      - {name: id, type: INT}
					      - {name: label, type: 'VARCHAR(20)'}
					    primaryKey: [id]
					    dataTests:
					      - rowCount: {min: 1}
					      - unique: [id]
					  - name: normalized
					    schema: %s
					    query: SELECT id, concat(name, /*suffix*/'') AS label FROM /*$source('raw')*/raw
					    parameters: {suffix: '!'}
					unitTests:
					  - name: fixtures
					    model: normalized
					    given:
					      raw:
					        columns: [id, name]
					        rows: [[1, 日本語]]
					    expect:
					      rows: [[1, 日本語!]]
					""".formatted(database, database, database);
			Path config = directory.resolve("models.yaml"), state = directory.resolve("state.json");
			Files.writeString(config, yaml);
			ExecuteMigrationModelsCommand command = command(config, state);
			command.run();
			assertTrue(command.getResult().isSuccess());
			assertFalse(command.getResult().transactional());
			assertEquals(List.of("normalized", "result"),
					command.getResult().models().stream().map(MigrationModelRunner.ModelResult::name).toList());
			assertEquals("日本語!", scalar(connection, "SELECT label FROM " + database + ".result"));
			assertTrue(command.getUnitTestResults().getFirst().match());
			assertTrue(command.getDataTestResults().isSuccess());
			command.setModifiedOnly(true);
			command.run();
			assertEquals(0, command.getResult().models().size());
			Files.writeString(config, yaml.replace("suffix: '!'", "suffix: '?'"));
			// Update the fixture's expectation alongside the changed model parameter.
			Files.writeString(config, Files.readString(config).replace("日本語!]]", "日本語?]]"));
			command.run();
			assertEquals(2, command.getResult().models().size());
			assertEquals("日本語?", scalar(connection, "SELECT label FROM " + database + ".result"));
			assertEquals("0", scalar(connection, "SELECT count() FROM system.tables WHERE database='" + database
					+ "' AND startsWith(name,'_sqlapp_model_')"));
		});
	}

	@Test
	void partialFailureKeepsEarlierPublicationsAndOldFailedTargetThenCanBeRerun() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			executor.materialize(connection, table("kept", database, "SELECT 1 AS id"), "SELECT 1 AS id");
			List<MigrationModel> models = List.of(table("published", database, "SELECT 7 AS id"),
					table("kept", database, "SELECT missing_function() AS id"),
					table("later", database, "SELECT 3 AS id"));
			var result = MigrationModelRunner.run(connection, MigrationModelPlan.of(models, List.of()));
			assertFalse(result.isSuccess());
			assertFalse(result.transactional());
			assertTrue(result.hasPublishedModels());
			assertEquals(
					List.of(MigrationModelRunner.Status.SUCCESS, MigrationModelRunner.Status.FAILED,
							MigrationModelRunner.Status.SKIPPED),
					result.models().stream().map(MigrationModelRunner.ModelResult::status).toList());
			assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".kept"));
			assertEquals("7", scalar(connection, "SELECT id FROM " + database + ".published"));
			var repaired = MigrationModelPlan.of(
					List.of(models.getFirst(), table("kept", database, "SELECT 9 AS id"), models.getLast()), List.of());
			assertTrue(MigrationModelRunner.run(connection, repaired).isSuccess());
			assertEquals("9", scalar(connection, "SELECT id FROM " + database + ".kept"));
		});
	}

	@Test
	void failedDataTestRetainsPublishedRowsButDoesNotAdvanceState() throws Exception {
		withDatabase((connection, database) -> {
			Path config = directory.resolve("tests.yaml"), state = directory.resolve("state.json");
			String yaml = """
					models:
					  - name: checked
					    schema: %s
					    materialized: table
					    query: SELECT 1 AS id
					    dataTests:
					      - rowCount: {min: 1}
					""".formatted(database);
			Files.writeString(config, yaml);
			var command = command(config, state);
			command.run();
			byte[] previous = Files.readAllBytes(state);
			Files.writeString(config, yaml.replace("SELECT 1", "SELECT 2").replace("min: 1", "min: 3"));
			Exception failure = assertThrows(Exception.class, command::run);
			assertTrue(failure.getMessage().contains("published models remain"), failure.getMessage());
			assertFalse(failure.getMessage().contains("were rolled back"));
			assertFalse(command.getResult().isSuccess());
			assertTrue(command.getResult().hasPublishedModels());
			assertArrayEquals(previous, Files.readAllBytes(state));
			assertEquals("2", scalar(connection, "SELECT id FROM " + database + ".checked"));
		});
	}

	@Test
	void declaredTypesRejectLossNullLengthAndDuplicateKeysBeforeReplacingOldData() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var columns = List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
					new MigrationModelColumn("label", DataType.VARCHAR, 3L, null, false),
					new MigrationModelColumn("amount", DataType.DECIMAL, 12L, 2, false));
			String original = "SELECT toInt32(5) AS id, '日本語' AS label, toDecimal128('1.23',2) AS amount";
			var model = new MigrationModel("typed", database, original, MigrationModel.Materialization.TABLE, Map.of(),
					columns, List.of("id"));
			executor.materialize(connection, model, original);
			for (String sql : List.of(original.replace("toInt32(5)", "toUInt64('18446744073709551615')"),
					original.replace("toInt32(5)", "CAST(NULL AS Nullable(Int32))"),
					original.replace("'日本語'", "'toolong'"), original.replace("'1.23',2", "'1.239',3"),
					original.replace("'日本語'", "unhex('FF')"), original + " UNION ALL " + original)) {
				assertThrows(Exception.class, () -> executor.materialize(connection, model, sql), sql);
				assertEquals("5", scalar(connection, "SELECT id FROM " + database + ".typed"));
			}
			assertEquals("0", scalar(connection, "SELECT count() FROM system.tables WHERE database='" + database
					+ "' AND startsWith(name,'_sqlapp_model_')"));
		});
	}

	@Test
	void changedIncrementalLineageFailsBeforeAnyEarlierPublication() throws Exception {
		withDatabase((connection, database) -> {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			executor.materialize(connection, table("first", database, "SELECT 1 AS id"), "SELECT 1 AS id");
			var incremental = new MigrationModel("inc", database, "SELECT 2 AS id",
					MigrationModel.Materialization.INCREMENTAL, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true)), List.of("id"));
			assertTrue(MigrationModelRunner.run(connection, MigrationModelPlan.of(List.of(incremental), List.of()))
					.isSuccess());
			var changed = new MigrationModel(incremental.name(), database, "SELECT 3 AS id",
					incremental.materialization(), incremental.parameters(), incremental.columns(),
					incremental.primaryKey());
			var plan = MigrationModelPlan.of(List.of(table("first", database, "SELECT 9 AS id"), changed), List.of());
			assertThrows(IllegalStateException.class, () -> MigrationModelRunner.run(connection, plan));
			assertEquals("1", scalar(connection, "SELECT id FROM " + database + ".first"));
		});
	}

	private MigrationModel table(String name, String database, String sql) {
		return new MigrationModel(name, database, sql, MigrationModel.Materialization.TABLE, Map.of());
	}

	private ExecuteMigrationModelsCommand command(Path config, Path state) throws Exception {
		var command = new ExecuteMigrationModelsCommand();
		DataSource source = (DataSource) Class.forName("com.clickhouse.jdbc.ClickHouseDataSource")
				.getConstructor(String.class, Properties.class).newInstance(url(), credentials());
		command.setDataSource(source);
		command.setConfigurationFile(config.toFile());
		command.setStateFile(state.toFile());
		return command;
	}

	private String scalar(Connection connection, String sql) throws Exception {
		try (var statement = connection.createStatement(); var rs = statement.executeQuery(sql)) {
			assertTrue(rs.next());
			return rs.getString(1);
		}
	}

	private String url() {
		return sourceUrl();
	}

	private Properties credentials() {
		Properties properties = new Properties();
		properties.setProperty("user", "default");
		properties.setProperty("password", "");
		return properties;
	}

	private interface DatabaseTest {
		void run(Connection connection, String database) throws Exception;
	}

	private void withDatabase(DatabaseTest test) throws Exception {
		String database = "sqlapp_test_" + UUID.randomUUID().toString().replace("-", "");
		try (Connection connection = DriverManager.getConnection(url(), credentials());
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
