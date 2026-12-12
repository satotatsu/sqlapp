/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.h2.model;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class H2MigrationModelTableTest {
	private Connection connection() throws SQLException {
		return DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID());
	}

	private MigrationModelColumn column(String name, DataType type, Long length, Integer scale) {
		return new MigrationModelColumn(name, type, length, scale, false);
	}

	private MigrationModel model(Materialization materialization) {
		return new MigrationModel("output", null, "SELECT 1 AS id, 'first' AS label", materialization, Map.of(),
				List.of(column("id", DataType.INT, null, null), column("label", DataType.VARCHAR, 12L, null)),
				List.of("id"));
	}

	private int integer(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getInt(1);
		}
	}

	private void noStages(Connection connection) throws SQLException {
		assertEquals(0, integer(connection,
				"SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME LIKE '_sqlapp_model_%'"));
	}

	private void sql(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	@Test
	void declaredTableRebuildPreservesDependentViewsAndEvaluatesQueryOnce() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model(Materialization.TABLE);
			executor.materialize(connection, model, model.sql());
			sql(connection, "CREATE VIEW child AS SELECT \"id\" FROM \"output\"");
			sql(connection, "CREATE SEQUENCE counter START WITH 2");
			executor.materialize(connection, model, "SELECT NEXT VALUE FOR counter AS id, 'second' AS label");
			assertEquals(2, integer(connection, "SELECT * FROM child"));
			assertEquals(3, integer(connection, "SELECT NEXT VALUE FOR counter"));
			noStages(connection);
		}
	}

	@Test
	void infersTableColumnsAndRebuildsWithoutChangingTheirTypes() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("inferred", "SELECT 1 AS id, CAST('a' AS VARCHAR(12)) AS label",
					Materialization.TABLE);
			executor.materialize(connection, model, model.sql());
			executor.materialize(connection, model, "SELECT 2 AS id, CAST('b' AS VARCHAR(12)) AS label");
			assertEquals(2, integer(connection, "SELECT id FROM \"inferred\""));
			noStages(connection);
		}
	}

	@Test
	void incrementalAddsUpdatesCompositeKeysKeepsUnselectedRowsAndAcceptsEmptyDelta() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("output", null, "SELECT 1 AS id, 'one' AS label",
					Materialization.INCREMENTAL, Map.of(), List.of(column("id", DataType.INT, null, null),
							column("label", DataType.VARCHAR, 12L, null), column("amount", DataType.INT, null, null)),
					List.of("id", "label"));
			assertFalse(executor.incrementalState(connection, model).exists());
			executor.materializeIncremental(connection, model, "SELECT 1 AS id, 'one' AS label, 10 AS amount", false,
					"first");
			assertEquals(new MigrationModelExecutor.IncrementalState(true, "first"),
					executor.incrementalState(connection, model));
			executor.materializeIncremental(connection, model,
					"SELECT 1 AS id, 'one' AS label, 20 AS amount UNION ALL SELECT 2, 'two', 30", true, "first");
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM \"output\""));
			assertEquals(20, integer(connection, "SELECT \"amount\" FROM \"output\" WHERE \"id\"=1"));
			executor.materializeIncremental(connection, model,
					"SELECT 3 AS id, 'three' AS label, 40 AS amount WHERE FALSE", true, "first");
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM \"output\""));
			assertThrows(IllegalArgumentException.class, () -> executor.materializeIncremental(connection, model,
					"SELECT 3 AS id, 'three' AS label, 40 AS amount", true, "changed"));
			executor.materializeIncremental(connection, model, "SELECT 3 AS id, 'three' AS label, 40 AS amount", false,
					"changed");
			assertEquals(1, integer(connection, "SELECT COUNT(*) FROM \"output\""));
			assertEquals("changed", executor.incrementalState(connection, model).fingerprint());
			noStages(connection);
		}
	}

	@Test
	void rejectsLossyConversionNullAndDuplicateKeysBeforeChangingOutput() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model(Materialization.INCREMENTAL);
			executor.materializeIncremental(connection, model, model.sql(), false, "original");
			for (String bad : List.of("SELECT 2 AS id, 'abcdefghijklmnop' AS label",
					"SELECT 1.1 AS id, 'short' AS label", "SELECT NULL AS id, 'short' AS label",
					"SELECT 2 AS id, 'short' AS label UNION ALL SELECT 2, 'dup'")) {
				assertThrows(Exception.class,
						() -> executor.materializeIncremental(connection, model, bad, true, "original"));
				assertEquals(1, integer(connection, "SELECT \"id\" FROM \"output\""));
				assertEquals("original", executor.incrementalState(connection, model).fingerprint());
				noStages(connection);
			}
		}
	}

	@Test
	void rejectsDecimalRoundingTemporalPrecisionLossAndBinaryTruncation() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var columns = List.of(column("n", DataType.DECIMAL, 5L, 2), column("t", DataType.TIMESTAMP, 3L, null),
					column("b", DataType.VARBINARY, 2L, null));
			var model = new MigrationModel("typed", null, "SELECT 1", Materialization.TABLE, Map.of(), columns,
					List.of());
			String good = "SELECT 1.25 AS n, TIMESTAMP '2026-01-01 00:00:00.123' AS t, X'0001' AS b";
			executor.materialize(connection, model, good);
			for (String bad : List.of(good.replace("1.25 AS", "1.255 AS"), good.replace("00.123'", "00.123456789'"),
					good.replace("X'0001'", "X'000102'"))) {
				assertThrows(Exception.class, () -> executor.materialize(connection, model, bad));
				assertEquals(1, integer(connection, "SELECT COUNT(*) FROM \"typed\""));
				noStages(connection);
			}
		}
	}

	@Test
	void nullableColumnsAcceptUntypedNullsAndParametersAreBoundForTables() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("param", null, "SELECT CAST(/*value*/1 AS INT) AS id, NULL AS label",
					Materialization.TABLE, Map.of("value", 7), model(Materialization.TABLE).columns(), List.of("id"));
			executor.materialize(connection, model, model.sql());
			assertEquals(7, integer(connection, "SELECT \"id\" FROM \"param\""));
			assertEquals(1, integer(connection, "SELECT COUNT(*) FROM \"param\" WHERE \"label\" IS NULL"));
			noStages(connection);
		}
	}

	@Test
	void lineageWriteFailureRollsBackRowsAndPreviousFingerprintTogether() throws Exception {
		try (var connection = connection()) {
			var model = model(Materialization.INCREMENTAL);
			MigrationModelExecutorResolver.resolve(connection).materializeIncremental(connection, model, model.sql(),
					false, "old");
			var drops = new java.util.concurrent.atomic.AtomicInteger();
			var faulty = faulty(connection, true, false, false, drops);
			var executor = MigrationModelExecutorResolver.resolve(faulty);
			var failure = assertThrows(SQLException.class, () -> executor.materializeIncremental(faulty, model,
					"SELECT 2 AS id, 'changed' AS label", false, "new"));
			assertFalse(executor.describeFailure(failure).contains("secret-row"));
			assertTrue(connection.getAutoCommit());
			assertEquals(1, integer(connection, "SELECT \"id\" FROM \"output\""));
			assertEquals("old", executor.incrementalState(faulty, model).fingerprint());
			assertEquals(2, drops.get());
			noStages(connection);
		}
	}

	@Test
	void lostCommitAcknowledgementRemainsUncertainEvenAfterAcknowledgedRollback() throws Exception {
		try (var connection = connection()) {
			var model = model(Materialization.INCREMENTAL);
			MigrationModelExecutorResolver.resolve(connection).materializeIncremental(connection, model, model.sql(),
					false, "old");
			var faulty = faulty(connection, false, true, false, new java.util.concurrent.atomic.AtomicInteger());
			var executor = MigrationModelExecutorResolver.resolve(faulty);
			var failure = assertThrows(H2ModelPublicationException.class, () -> executor.materializeIncremental(faulty,
					model, "SELECT 2 AS id, 'changed' AS label", false, "new"));
			assertEquals(H2ModelPublicationException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
			assertTrue(executor.describeFailure(failure).contains("COMMIT_UNCERTAIN"));
			assertFalse(executor.describeFailure(failure).contains("secret-row"));
			assertEquals(2, integer(connection, "SELECT \"id\" FROM \"output\""));
			assertEquals("new", executor.incrementalState(faulty, model).fingerprint());
			noStages(connection);
		}
	}

	@Test
	void unconfirmedRollbackDoesNotImplicitlyCommitThroughCleanupOrAutoCommitRestoration() throws Exception {
		try (var connection = connection()) {
			var model = model(Materialization.INCREMENTAL);
			MigrationModelExecutorResolver.resolve(connection).materializeIncremental(connection, model, model.sql(),
					false, "old");
			var drops = new java.util.concurrent.atomic.AtomicInteger();
			var faulty = faulty(connection, true, false, true, drops);
			var executor = MigrationModelExecutorResolver.resolve(faulty);
			var failure = assertThrows(H2ModelPublicationException.class, () -> executor.materializeIncremental(faulty,
					model, "SELECT 2 AS id, 'changed' AS label", false, "new"));
			assertEquals(H2ModelPublicationException.Outcome.ROLLBACK_UNCONFIRMED, failure.outcome());
			assertFalse(connection.getAutoCommit());
			assertEquals(0, drops.get());
			connection.rollback();
			connection.setAutoCommit(true);
			assertEquals(1, integer(connection, "SELECT \"id\" FROM \"output\""));
			assertEquals("old", MigrationModelExecutorResolver.resolve(connection).incrementalState(connection, model)
					.fingerprint());
		}
	}

	private Connection faulty(Connection connection, boolean stateFailure, boolean commitFailure,
			boolean rollbackFailure, java.util.concurrent.atomic.AtomicInteger drops) {
		return (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("commit") && commitFailure) {
						connection.commit();
						throw new SQLException("secret-row commit response lost");
					}
					if (method.getName().equals("rollback") && rollbackFailure)
						throw new SQLException("secret-row rollback response lost");
					if (method.getName().equals("prepareStatement")) {
						String query = args[0].toString();
						if (query.startsWith("DROP TABLE"))
							drops.incrementAndGet();
						if (stateFailure && query.startsWith("INSERT INTO \"PUBLIC\".\"_sqlapp_transform_state\""))
							throw new SQLException("secret-row lineage failure");
					}
					try {
						return method.invoke(connection, args);
					} catch (java.lang.reflect.InvocationTargetException failure) {
						throw failure.getCause();
					}
				});
	}

	@Test
	void tablePublicationInvalidatesEarlierIncrementalLineage() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var incremental = model(Materialization.INCREMENTAL);
			executor.materializeIncremental(connection, incremental, incremental.sql(), false, "old");
			var table = model(Materialization.TABLE);
			executor.materialize(connection, table, "SELECT 2 AS id, 'table' AS label");
			assertNull(executor.incrementalState(connection, incremental).fingerprint());
			assertThrows(IllegalArgumentException.class,
					() -> executor.materializeIncremental(connection, incremental, incremental.sql(), true, "old"));
			assertEquals(2, integer(connection, "SELECT \"id\" FROM \"output\""));
			noStages(connection);
		}
	}

	@Test
	void emptyFirstBuildAndPrimaryKeyOnlyDeltaWork() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("keys", null, "SELECT 1 AS id", Materialization.INCREMENTAL, Map.of(),
					List.of(column("id", DataType.INT, null, null)), List.of("id"));
			executor.materializeIncremental(connection, model, "SELECT 1 AS id WHERE FALSE", false, "f");
			assertEquals(0, integer(connection, "SELECT COUNT(*) FROM \"keys\""));
			executor.materializeIncremental(connection, model, model.sql(), true, "f");
			executor.materializeIncremental(connection, model, model.sql(), true, "f");
			assertEquals(1, integer(connection, "SELECT COUNT(*) FROM \"keys\""));
			noStages(connection);
		}
	}

	@Test
	void failedRawQueryDoesNotLeaveSessionStagesOrPublishPersistentOutput() throws Exception {
		try (var connection = connection()) {
			sql(connection, "CREATE TABLE bad_input(id INT); INSERT INTO bad_input VALUES(0), (1)");
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model(Materialization.TABLE);
			assertThrows(SQLException.class,
					() -> executor.materialize(connection, model, "SELECT 1/id AS id, 'x' AS label FROM bad_input"));
			assertEquals(0,
					integer(connection, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME='output'"));
			noStages(connection);
		}
	}

	@Test
	void zonedTimestampKeepsItsOffsetAndNanosecondsAndCannotSilentlyLoseItsZone() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			String select = "SELECT TIMESTAMP WITH TIME ZONE '2026-01-01 01:02:03.123456789+03:00' AS t";
			var zoned = new MigrationModel("zoned", null, select, Materialization.TABLE, Map.of(),
					List.of(column("t", DataType.TIMESTAMP_WITH_TIMEZONE, 9L, null)), List.of());
			executor.materialize(connection, zoned, select);
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT \"t\" FROM \"zoned\"")) {
				assertTrue(rows.next());
				assertEquals(java.time.OffsetDateTime.parse("2026-01-01T01:02:03.123456789+03:00"),
						rows.getObject(1, java.time.OffsetDateTime.class));
			}
			var local = new MigrationModel("local_time", null, select, Materialization.TABLE, Map.of(),
					List.of(column("t", DataType.TIMESTAMP, 9L, null)), List.of());
			assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, local, select));
			noStages(connection);
		}
	}

	@Test
	void acknowledgedCommitSurvivesCleanupAndConnectionRestoreFailures() throws Exception {
		for (boolean restore : List.of(false, true))
			try (var connection = connection()) {
				var model = model(Materialization.INCREMENTAL);
				MigrationModelExecutorResolver.resolve(connection).materializeIncremental(connection, model,
						model.sql(), false, "old");
				Connection faulty = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
						new Class<?>[] { Connection.class }, (proxy, method, args) -> {
							if (restore && method.getName().equals("setAutoCommit") && Boolean.TRUE.equals(args[0]))
								throw new SQLException("secret-row restore failure");
							if (!restore && method.getName().equals("prepareStatement")
									&& args[0].toString().startsWith("DROP TABLE"))
								throw new SQLException("secret-row cleanup failure");
							try {
								return method.invoke(connection, args);
							} catch (java.lang.reflect.InvocationTargetException failure) {
								throw failure.getCause();
							}
						});
				var executor = MigrationModelExecutorResolver.resolve(faulty);
				var failure = assertThrows(H2ModelPublicationException.class, () -> executor
						.materializeIncremental(faulty, model, "SELECT 2 AS id, 'new' AS label", false, "new"));
				assertEquals(restore ? H2ModelPublicationException.Outcome.PUBLISHED_CONNECTION_RESTORE_FAILED
						: H2ModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED, failure.outcome());
				assertFalse(executor.describeFailure(failure).contains("secret-row"));
				connection.setAutoCommit(true);
				assertEquals(2, integer(connection, "SELECT \"id\" FROM \"output\""));
				assertEquals("new", MigrationModelExecutorResolver.resolve(connection)
						.incrementalState(connection, model).fingerprint());
			}
	}

	@Test
	void failedRollbackCannotTurnAnUncertainCommitIntoAnOrdinaryRollbackFailure() throws Exception {
		try (var connection = connection()) {
			var model = model(Materialization.INCREMENTAL);
			MigrationModelExecutorResolver.resolve(connection).materializeIncremental(connection, model, model.sql(),
					false, "old");
			var drops = new java.util.concurrent.atomic.AtomicInteger();
			var faulty = faulty(connection, false, true, true, drops);
			var executor = MigrationModelExecutorResolver.resolve(faulty);
			var failure = assertThrows(H2ModelPublicationException.class, () -> executor.materializeIncremental(faulty,
					model, "SELECT 2 AS id, 'new' AS label", false, "new"));
			assertEquals(H2ModelPublicationException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
			assertFalse(connection.getAutoCommit());
			assertEquals(0, drops.get());
			connection.rollback();
			connection.setAutoCommit(true);
			assertEquals(2, integer(connection, "SELECT \"id\" FROM \"output\""));
			assertEquals("new", MigrationModelExecutorResolver.resolve(connection).incrementalState(connection, model)
					.fingerprint());
		}
	}

	@Test
	void declarationReorderingPreservesPhysicalTableAndColumnValues() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var original = model(Materialization.TABLE);
			executor.materialize(connection, original, original.sql());
			var reordered = new MigrationModel(original.name(), null, original.sql(), Materialization.TABLE, Map.of(),
					List.of(original.columns().get(1), original.columns().get(0)), original.primaryKey());
			executor.materialize(connection, reordered, "SELECT 2 AS id, 'reordered' AS label");
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT * FROM \"output\"")) {
				assertTrue(rows.next());
				assertEquals("id", rows.getMetaData().getColumnName(1));
				assertEquals(2, rows.getInt(1));
				assertEquals("reordered", rows.getString(2));
			}
			noStages(connection);
		}
	}

	@Test
	void fixedBinaryPaddingAndMissingDeclaredLengthAreRejected() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			for (Long length : java.util.Arrays.asList(null, 4L)) {
				var model = new MigrationModel("binary_data", null, "SELECT 1", Materialization.TABLE, Map.of(),
						List.of(column("b", DataType.BINARY, length, null)), List.of());
				String select = length == null ? "SELECT CAST(X'01000000' AS BINARY(4)) AS b" : "SELECT X'01' AS b";
				assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, model, select));
				noStages(connection);
			}
		}
	}

	@Test
	void persistsLineageAcrossFileDatabaseReopen(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		String url = "jdbc:h2:file:"
				+ directory.resolve("persistent_models").toAbsolutePath().toString().replace('\\', '/');
		var model = model(Materialization.INCREMENTAL);
		try (var connection = DriverManager.getConnection(url)) {
			MigrationModelExecutorResolver.resolve(connection).materializeIncremental(connection, model, model.sql(),
					false, "persisted");
		}
		try (var connection = DriverManager.getConnection(url)) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertEquals("persisted", executor.incrementalState(connection, model).fingerprint());
			executor.materializeIncremental(connection, model, "SELECT 2 AS id, 'reopened' AS label", true,
					"persisted");
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM \"output\""));
			noStages(connection);
		}
	}

	@Test
	void explicitSchemaOwnsItsRegistryWhileStagesFollowTheConnectionSchema() throws Exception {
		try (var connection = connection()) {
			sql(connection, "CREATE SCHEMA \"CaseSchema\"");
			var base = model(Materialization.INCREMENTAL);
			var model = new MigrationModel(base.name(), "CaseSchema", base.sql(), base.materialization(),
					base.parameters(), base.columns(), base.primaryKey());
			var executor = MigrationModelExecutorResolver.resolve(connection);
			executor.materializeIncremental(connection, model, model.sql(), false, "schema");
			connection.setSchema("CaseSchema");
			executor.materializeIncremental(connection, model, "SELECT 2 AS id, 'second' AS label", true, "schema");
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM \"CaseSchema\".\"output\""));
			assertEquals(1, integer(connection,
					"SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='CaseSchema' AND TABLE_NAME='_sqlapp_transform_state'"));
			assertEquals(0, integer(connection,
					"SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME='_sqlapp_transform_state'"));
			noStages(connection);
		}
	}

	@Test
	void rejectsSchemaChangesEvenOnFullRefresh() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model(Materialization.INCREMENTAL);
			executor.materializeIncremental(connection, model, model.sql(), false, "original");
			sql(connection, "ALTER TABLE \"output\" ALTER COLUMN \"label\" VARCHAR(30)");
			assertThrows(IllegalArgumentException.class,
					() -> executor.materializeIncremental(connection, model, model.sql(), false, "changed"));
			assertEquals("original", executor.incrementalState(connection, model).fingerprint());
			assertEquals(1, integer(connection, "SELECT \"id\" FROM \"output\""));
			noStages(connection);
		}
	}

	@Test
	void rejectsUnmanagedLineageTableAndReferencingForeignKeysBeforePublication() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model(Materialization.INCREMENTAL);
			sql(connection, "CREATE TABLE \"_sqlapp_transform_state\"(id INT)");
			assertThrows(IllegalArgumentException.class,
					() -> executor.materializeIncremental(connection, model, model.sql(), false, "f"));
			assertEquals(0,
					integer(connection, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME='output'"));
		}
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model(Materialization.TABLE);
			executor.materialize(connection, model, model.sql());
			sql(connection, "CREATE TABLE child(id INT REFERENCES \"output\"(\"id\"))");
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(model)));
		}
	}
}
