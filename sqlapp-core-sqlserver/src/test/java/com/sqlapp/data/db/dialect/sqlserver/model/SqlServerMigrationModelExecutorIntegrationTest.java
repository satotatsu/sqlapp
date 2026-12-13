/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.model;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

/** Opt-in real SQL Server; all objects use a unique test schema. */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_SQLSERVER_MODELS_URL", matches = ".+")
class SqlServerMigrationModelExecutorIntegrationTest {
	private final String schema = "sqlapp_model_" + UUID.randomUUID().toString().replace("-", "");

	private Connection open() throws SQLException {
		var connection = DriverManager.getConnection(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_URL"),
				System.getenv().getOrDefault("SQLAPP_TEST_SQLSERVER_MODELS_USER", "sa"),
				System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_PASSWORD"));
		sql(connection, "CREATE SCHEMA [" + schema + "]");
		return connection;
	}

	private MigrationModel model(MigrationModel.Materialization kind, MigrationModel.Storage storage) {
		return new MigrationModel("Order", schema, "SELECT 1 AS id,CAST(N'one' AS nvarchar(8)) AS label", kind,
				Map.of(),
				kind == MigrationModel.Materialization.VIEW ? List.of()
						: List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
								new MigrationModelColumn("label", DataType.NVARCHAR, 8L, null, false)),
				kind == MigrationModel.Materialization.VIEW ? List.of() : List.of("id"), storage);
	}

	private String target() {
		return "[" + schema + "].[Order]";
	}

	private void sql(Connection c, String text) throws SQLException {
		try (var s = c.createStatement()) {
			s.execute(text);
		}
	}

	private Object scalar(Connection c, String text) throws SQLException {
		try (var s = c.createStatement(); var r = s.executeQuery(text)) {
			assertTrue(r.next());
			return r.getObject(1);
		}
	}

	private long number(Connection c, String text) throws SQLException {
		return ((Number) scalar(c, text)).longValue();
	}

	@FunctionalInterface
	private interface Work {
		void run(MigrationModelExecutor executor) throws Exception;
	}

	private void run(Connection c, List<MigrationModel> models, Work work) throws Exception {
		var executor = MigrationModelExecutorResolver.resolve(c);
		executor.validateModels(c, models);
		c.setAutoCommit(false);
		try {
			executor.beginRun(c, models, MigrationModelExecutionSettings.DEFAULT);
			work.run(executor);
			c.commit();
		} catch (Exception failure) {
			c.rollback();
			throw failure;
		} finally {
			executor.endRun(c);
			c.setAutoCommit(true);
		}
	}

	@Test
	void rowstoreRefreshPreservesObjectIndexesViewsAndSessionSettings() throws Exception {
		try (var c = open()) {
			var model = model(MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			long options = number(c, "SELECT @@OPTIONS"), timeout = number(c, "SELECT @@LOCK_TIMEOUT");
			run(c, List.of(model), e -> {
				assertInstanceOf(SqlServerMigrationModelExecutor.class, e);
				e.materialize(c, model, model.sql());
			});
			long id = number(c, "SELECT OBJECT_ID(N'" + target() + "')");
			sql(c, "CREATE INDEX extra ON " + target() + "(label)");
			sql(c, "CREATE VIEW [" + schema + "].[child] AS SELECT * FROM " + target());
			run(c, List.of(model), e -> e.materialize(c, model, "SELECT 2 AS id,N'two' AS label"));
			assertEquals(id, number(c, "SELECT OBJECT_ID(N'" + target() + "')"));
			assertEquals(2, number(c, "SELECT id FROM [" + schema + "].[child]"));
			assertEquals(options, number(c, "SELECT @@OPTIONS"));
			assertEquals(timeout, number(c, "SELECT @@LOCK_TIMEOUT"));
		}
	}

	@Test
	void columnstoreIncrementalUsesNonclusteredPrimaryKeyAndKeepsLineage() throws Exception {
		try (var c = open()) {
			var model = model(MigrationModel.Materialization.INCREMENTAL, MigrationModel.Storage.COLUMNSTORE);
			run(c, List.of(model), e -> e.materializeIncremental(c, model, model.sql(), false, "one"));
			assertEquals(1, number(c,
					"SELECT count(*) FROM sys.indexes WHERE object_id=OBJECT_ID(N'" + target() + "') AND type=5"));
			assertEquals(2, number(c, "SELECT type FROM sys.indexes WHERE object_id=OBJECT_ID(N'" + target()
					+ "') AND is_primary_key=1"));
			run(c, List.of(model), e -> {
				assertEquals("one", e.incrementalState(c, model).fingerprint());
				e.materializeIncremental(c, model, "SELECT 1 AS id,N'changed' AS label UNION ALL SELECT 2,N'two'", true,
						"one");
			});
			assertEquals(2, number(c, "SELECT count(*) FROM " + target()));
			assertEquals("changed", scalar(c, "SELECT label FROM " + target() + " WHERE id=1"));
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(model), e -> e.materializeIncremental(c, model, model.sql(), true, "new")));
		}
	}

	@Test
	void viewsAlterWithoutDroppingDependentsAndRollbackInvalidDefinitions() throws Exception {
		try (var c = open()) {
			var model = model(MigrationModel.Materialization.VIEW, MigrationModel.Storage.DEFAULT);
			run(c, List.of(model), e -> e.materialize(c, model, model.sql()));
			sql(c, "CREATE VIEW [" + schema + "].[child] AS SELECT id FROM " + target());
			run(c, List.of(model), e -> e.materialize(c, model, "WITH x AS(SELECT 3 AS id) SELECT id FROM x"));
			assertEquals(3, number(c, "SELECT id FROM [" + schema + "].[child]"));
			assertThrows(SQLException.class,
					() -> run(c, List.of(model), e -> e.materialize(c, model, "SELECT * FROM missing")));
			assertEquals(3, number(c, "SELECT id FROM [" + schema + "].[child]"));
		}
	}

	@Test
	void invalidRowsRollbackDataAndLineageAndDoNotSilentlyTruncate() throws Exception {
		try (var c = open()) {
			var model = model(MigrationModel.Materialization.INCREMENTAL, MigrationModel.Storage.ROWSTORE);
			run(c, List.of(model), e -> e.materializeIncremental(c, model, model.sql(), false, "one"));
			for (String query : List.of("SELECT 2 AS id,N'123456789' AS label", "SELECT NULL AS id,N'bad' AS label",
					"SELECT 2 AS id,N'a' AS label UNION ALL SELECT 2,N'b'"))
				assertThrows(Exception.class,
						() -> run(c, List.of(model), e -> e.materializeIncremental(c, model, query, false, "new")));
			assertEquals("one", scalar(c, "SELECT label FROM " + target()));
			run(c, List.of(model), e -> assertEquals("one", e.incrementalState(c, model).fingerprint()));
		}
	}

	@Test
	void cteQueryAndParametersAreEvaluatedOnce() throws Exception {
		try (var c = open()) {
			sql(c, "CREATE SEQUENCE [" + schema + "].[counter] AS int START WITH 1");
			var model = new MigrationModel("Order", schema,
					"WITH x AS(SELECT /*v*/1 AS n) SELECT NEXT VALUE FOR [" + schema + "].[counter] AS id,n FROM x",
					MigrationModel.Materialization.TABLE, Map.of("v", 9));
			run(c, List.of(model), e -> e.materialize(c, model, model.sql()));
			assertEquals(1, number(c, "SELECT id FROM " + target()));
			assertEquals(9, number(c, "SELECT n FROM " + target()));
			assertEquals(2, number(c, "SELECT NEXT VALUE FOR [" + schema + "].[counter]"));
		}
	}

	@Test
	void unmanagedOutputsAndStorageChangesAreRejected() throws Exception {
		try (var c = open()) {
			var model = model(MigrationModel.Materialization.TABLE, MigrationModel.Storage.ROWSTORE);
			sql(c, "CREATE TABLE " + target() + "(id int)");
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(model), e -> e.materialize(c, model, model.sql())));
			sql(c, "DROP TABLE " + target());
			run(c, List.of(model), e -> e.materialize(c, model, model.sql()));
			var columnstore = model(MigrationModel.Materialization.TABLE, MigrationModel.Storage.COLUMNSTORE);
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(columnstore), e -> e.materialize(c, columnstore, columnstore.sql())));
		}
	}
}
