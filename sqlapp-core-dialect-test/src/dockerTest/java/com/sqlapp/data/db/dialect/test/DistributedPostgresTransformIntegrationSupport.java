/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.*;
import com.sqlapp.jdbc.bulk.*;
import com.sqlapp.data.db.command.migration.model.MigrationModelRunner;

/**
 * Shared behavior assertions; every test uses a new schema in an owned
 * disposable engine.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class DistributedPostgresTransformIntegrationSupport {
	protected abstract Connection open() throws SQLException;

	protected String schema;
	protected Connection connection;
	protected static final MigrationModelExecutionSettings DELETE = new MigrationModelExecutionSettings(
			MigrationModelExecutionSettings.Replacement.DELETE, null);

	@BeforeEach
	void connect() throws Exception {
		connection = open();
		schema = "transform_" + UUID.randomUUID().toString().replace("-", "");
		sql("CREATE SCHEMA " + schema);
		connection.setAutoCommit(false);
	}

	@AfterEach
	void cleanup() throws Exception {
		try {
			if (!connection.getAutoCommit())
				connection.rollback();
			connection.setAutoCommit(true);
			sql("DROP SCHEMA " + schema + " CASCADE");
		} finally {
			connection.close();
		}
	}

	protected void sql(String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	protected Object scalar(String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getObject(1);
		}
	}

	protected MigrationModel model(String name, MigrationModel.Materialization kind, boolean declared) {
		return new MigrationModel(name, schema, "SELECT 1 AS id, 'one' AS value", kind, Map.of(),
				declared ? List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, false)) : List.of(),
				declared ? List.of("id") : List.of());
	}

	protected MigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		var executor = MigrationModelExecutorResolver.resolve(connection);
		executor.validateModels(connection, List.of(models));
		executor.beginRun(connection, List.of(models), MigrationModelExecutionSettings.DEFAULT);
		return executor;
	}

	@Test
	void tableAndViewRefreshPreserveIdentityAndRollback() throws Exception {
		var table = model("Order", MigrationModel.Materialization.TABLE, false);
		var view = model("summary", MigrationModel.Materialization.VIEW, false);
		var executor = begin(table, view);
		executor.materialize(connection, table, "SELECT 1 AS id, 'one' AS value");
		executor.materialize(connection, view, "SELECT * FROM " + executor.relation(table));
		connection.commit();
		Object oid = scalar("SELECT '" + executor.relation(table) + "'::regclass::oid");
		connection.commit();
		executor = begin(table, view);
		executor.materialize(connection, table, "SELECT 2 AS id, 'two' AS value");
		connection.commit();
		assertEquals(oid, scalar("SELECT '" + executor.relation(table) + "'::regclass::oid"));
		assertEquals(2L, ((Number) scalar("SELECT id FROM " + executor.relation(view))).longValue());
		connection.commit();
		executor = begin(table);
		executor.materialize(connection, table, "SELECT 3 AS id, 'bad' AS value");
		connection.rollback();
		assertEquals(2L, ((Number) scalar("SELECT id FROM " + executor.relation(table))).longValue());
	}

	@Test
	void declaredIncrementalMergeRetainsLineage() throws Exception {
		var model = model("fact", MigrationModel.Materialization.INCREMENTAL, true);
		var executor = begin(model);
		executor.materializeIncremental(connection, model, "SELECT 1 AS id, 'one' AS value", false, "lineage");
		connection.commit();
		executor = begin(model);
		assertEquals("lineage", executor.incrementalState(connection, model).fingerprint());
		executor.materializeIncremental(connection, model, "SELECT 1 AS id,'updated' AS value UNION ALL SELECT 2,'two'",
				true, "lineage");
		connection.commit();
		assertEquals(2L, ((Number) scalar("SELECT count(*) FROM " + executor.relation(model))).longValue());
		assertEquals("updated", scalar("SELECT value FROM " + executor.relation(model) + " WHERE id=1"));
	}

	@Test
	void rejectsUnmanagedOutputsBeforeChangingData() throws Exception {
		connection.commit();
		connection.setAutoCommit(true);
		sql("CREATE TABLE " + schema + ".fact(id integer)");
		sql("INSERT INTO " + schema + ".fact VALUES(9)");
		connection.setAutoCommit(false);
		var model = model("fact", MigrationModel.Materialization.TABLE, false);
		assertThrows(IllegalArgumentException.class, () -> begin(model));
		connection.rollback();
		assertEquals(9L, ((Number) scalar("SELECT id FROM " + schema + ".fact")).longValue());
	}

	@Test
	void rejectsLossyValuesAndDuplicateKeysWithoutPublishing() throws Exception {
		var model = model("fact", MigrationModel.Materialization.INCREMENTAL, true);
		var executor = begin(model);
		assertThrows(IllegalArgumentException.class, () -> executor.materializeIncremental(connection, model,
				"SELECT 1 AS id,'too-long-for-contract' AS value", false, "lineage"));
		connection.rollback();
		var next = begin(model);
		assertThrows(Exception.class, () -> next.materializeIncremental(connection, model,
				"SELECT 1 AS id,'one' AS value UNION ALL SELECT 1,'two'", false, "lineage"));
		connection.rollback();
		assertNull(scalar("SELECT to_regclass('" + schema + ".fact')"));
	}

	@Test
	void runnerRollsBackEarlierModelsOnLaterFailure() throws Exception {
		connection.commit();
		connection.setAutoCommit(true);
		var first = model("first", MigrationModel.Materialization.TABLE, false);
		var broken = new MigrationModel("broken", schema, "SELECT * FROM /*$ref*/first WHERE nonexistent=1",
				MigrationModel.Materialization.TABLE, Map.of());
		var plan = MigrationModelPlan.of(List.of(first, broken), List.of());
		var result = MigrationModelRunner.run(connection, plan, plan.models(), MigrationModelRunner.Options.DEFAULT);
		assertFalse(result.isSuccess());
		assertTrue(result.transactional());
		assertNull(scalar("SELECT to_regclass('" + schema + ".first')"));
		assertNull(result.evidence().statusQuery());
	}

	@Test
	void rejectsTruncateBeforeAnyOutputDdl() throws Exception {
		var executor = MigrationModelExecutorResolver.resolve(connection);
		var model = model("fact", MigrationModel.Materialization.TABLE, false);
		assertThrows(IllegalArgumentException.class, () -> executor.beginRun(connection, List.of(model),
				new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.TRUNCATE, null)));
		assertNull(scalar("SELECT to_regclass('" + schema + ".fact')"));
	}

	@Test
	void conflictingPublicationCannotCommitOverAnOpenRun() throws Exception {
		var model = model("fact", MigrationModel.Materialization.TABLE, true);
		var executor = begin(model);
		executor.materialize(connection, model, "SELECT 1 AS id,'one' AS value");
		connection.commit();
		executor = begin(model);
		executor.materialize(connection, model, "SELECT 2 AS id,'two' AS value");
		try (var second = open()) {
			second.setAutoCommit(false);
			var competing = MigrationModelExecutorResolver.resolve(second);
			var quick = new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.DELETE,
					java.time.Duration.ofMillis(250));
			var conflict = assertThrows(Exception.class, () -> {
				competing.validateModels(second, List.of(model));
				competing.beginRun(second, List.of(model), quick);
				competing.materialize(second, model, "SELECT 3 AS id,'three' AS value");
				second.commit();
			});
			Throwable cause = conflict;
			while (!(cause instanceof SQLException) && cause.getCause() != null)
				cause = cause.getCause();
			assertInstanceOf(SQLException.class, cause);
			assertTrue(List.of("40001", "55P03", "57014").contains(((SQLException) cause).getSQLState()),
					cause.toString());
			second.rollback();
		}
		connection.rollback();
		assertEquals(1L, ((Number) scalar("SELECT id FROM " + schema + ".fact")).longValue());
	}

	@Test
	void preservesIndexesAndEnforcesChecks() throws Exception {
		var model = model("fact", MigrationModel.Materialization.TABLE, true);
		var executor = begin(model);
		executor.materialize(connection, model, "SELECT 1 AS id,'one' AS value");
		connection.commit();
		connection.setAutoCommit(true);
		sql("CREATE INDEX fact_value ON " + schema + ".fact(value)");
		sql("ALTER TABLE " + schema + ".fact ADD CONSTRAINT positive CHECK(id>0)");
		connection.setAutoCommit(false);
		var next = begin(model);
		assertThrows(SQLException.class, () -> next.materialize(connection, model, "SELECT -1 AS id,'bad' AS value"));
		connection.rollback();
		assertEquals(1L, ((Number) scalar("SELECT id FROM " + schema + ".fact")).longValue());
		assertNotNull(scalar("SELECT to_regclass('" + schema + ".fact_value')"));
	}

	@Test
	void rejectsForeignKeyTargetsAndChangedColumnContracts() throws Exception {
		var model = model("fact", MigrationModel.Materialization.TABLE, true);
		var executor = begin(model);
		executor.materialize(connection, model, "SELECT 1 AS id,'one' AS value");
		connection.commit();
		connection.setAutoCommit(true);
		sql("CREATE TABLE " + schema + ".child(id integer REFERENCES " + schema + ".fact(id))");
		connection.setAutoCommit(false);
		assertThrows(IllegalArgumentException.class, () -> begin(model));
		connection.rollback();
		connection.setAutoCommit(true);
		sql("DROP TABLE " + schema + ".child");
		connection.setAutoCommit(false);
		var changed = new MigrationModel("fact", schema, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(new MigrationModelColumn("id", DataType.BIGINT, null, null, true)), List.of("id"));
		assertThrows(IllegalArgumentException.class, () -> begin(changed));
		connection.rollback();
		assertEquals(1L, ((Number) scalar("SELECT id FROM " + schema + ".fact")).longValue());
	}

	@Test
	void runnerCommitsAllMaterializationsAndLeavesNoStages() throws Exception {
		connection.commit();
		connection.setAutoCommit(true);
		var first = model("first", MigrationModel.Materialization.TABLE, false);
		var fact = new MigrationModel("fact", schema, "SELECT id,value FROM /*$ref*/first",
				MigrationModel.Materialization.INCREMENTAL, Map.of(),
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, false)),
				List.of("id"));
		var view = new MigrationModel("summary", schema, "SELECT count(*) AS n FROM /*$ref*/fact",
				MigrationModel.Materialization.VIEW, Map.of());
		var plan = MigrationModelPlan.of(List.of(first, fact, view), List.of());
		var result = MigrationModelRunner.run(connection, plan, plan.models(), MigrationModelRunner.Options.DEFAULT);
		assertTrue(result.isSuccess(), result.models().toString());
		assertTrue(result.transactional());
		assertNull(result.evidence().transactionId());
		assertEquals(MigrationModelExecutionSettings.Replacement.DELETE, result.evidence().replacement());
		assertEquals(1L, ((Number) scalar("SELECT n FROM " + schema + ".summary")).longValue());
		assertEquals(0L, ((Number) scalar(
				"SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE c.relname LIKE 'sqlapp_model_%' AND c.relkind='r'"))
				.longValue());
	}

	@Test
	void rejectsReadOnlyConnectionsBeforeOutputChanges() throws Exception {
		connection.setReadOnly(true);
		var model = model("fact", MigrationModel.Materialization.TABLE, true);
		assertThrows(IllegalArgumentException.class, () -> begin(model));
		connection.rollback();
		connection.setReadOnly(false);
		assertNull(scalar("SELECT to_regclass('" + schema + ".fact')"));
	}

}
