/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.model;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.*;
import com.sqlapp.jdbc.bulk.*;

/** Opt in only against a disposable PostgreSQL database. All DDL is rolled back. */
@EnabledIfEnvironmentVariable(named="SQLAPP_TEST_POSTGRES_MODELS_URL", matches=".+")
class PostgresMigrationModelIntegrationTest {
	Connection connection;
	MigrationModelExecutor executor;
	String schema;
	@BeforeEach void connect() throws Exception {
		connection = DriverManager.getConnection(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_URL"),
			System.getenv("SQLAPP_TEST_POSTGRES_MODELS_USER"), System.getenv("SQLAPP_TEST_POSTGRES_MODELS_PASSWORD"));
		connection.setAutoCommit(false);
		schema = "model_" + UUID.randomUUID().toString().replace("-", "");
		executor = MigrationModelExecutorResolver.resolve(connection);
	}
	@AfterEach void close() throws Exception {
		if (connection != null) { try { connection.rollback(); } finally { connection.close(); } }
	}
	MigrationModel model(MigrationModel.Materialization kind, List<MigrationModelColumn> columns, List<String> keys) {
		return new MigrationModel("Order", schema, "SELECT 1", kind, Map.of("value", "O'Reilly"), columns, keys);
	}
	MigrationModel incremental() {
		return model(MigrationModel.Materialization.INCREMENTAL,
			List.of(new MigrationModelColumn("id", DataType.INT, null, null, false),
				new MigrationModelColumn("part", DataType.INT, null, null, false),
				new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, true)), List.of("id", "part"));
	}
	Object scalar(String sql) throws Exception {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) { rows.next(); return rows.getObject(1); }
	}
	void sql(String sql) throws Exception { try (var statement = connection.createStatement()) { statement.execute(sql); } }
	void noStage() throws Exception {
		assertEquals(0L, scalar("SELECT count(*) FROM pg_class WHERE relnamespace=pg_my_temp_schema() AND relname LIKE 'sqlapp_model_%'"));
	}
	@Test void buildsRebuildsViewsTablesAndParameters() throws Exception {
		var view = model(MigrationModel.Materialization.VIEW, List.of(), List.of());
		executor.materialize(connection, view, "SELECT /*value*/'x' AS name");
		assertEquals("O'Reilly", scalar("SELECT name FROM " + executor.relation(view)));
		executor.materialize(connection, view, "SELECT 2 AS id");
		var table = model(MigrationModel.Materialization.TABLE, List.of(), List.of());
		executor.materialize(connection, table, "SELECT 3 AS id");
		executor.materialize(connection, table, "SELECT 4 AS id");
		assertEquals(4, scalar("SELECT id FROM " + executor.relation(table)));
		executor.materialize(connection, view, "SELECT 5 AS id");
		assertEquals(5, scalar("SELECT id FROM " + executor.relation(view)));
		noStage();
	}
	@Test void mergesCompositeKeysAndEmptyDeltaAndFullRefresh() throws Exception {
		var model = incremental();
		executor.materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'old' AS value", false, "lineage");
		executor.materializeIncremental(connection, model, "SELECT * FROM (VALUES (1,1,'new'),(1,2,'added')) t(id,part,value)", true, "lineage");
		executor.materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'empty' AS value WHERE false", true, "lineage");
		assertEquals(2L, scalar("SELECT count(*) FROM " + executor.relation(model)));
		assertEquals("new", scalar("SELECT value FROM " + executor.relation(model) + " WHERE part=1"));
		assertEquals("lineage", executor.incrementalState(connection, model).fingerprint());
		executor.materializeIncremental(connection, model, "SELECT 2 AS id, 3 AS part, 'reset' AS value", false, "new-lineage");
		assertEquals(1L, scalar("SELECT count(*) FROM " + executor.relation(model)));
		assertEquals("new-lineage", executor.incrementalState(connection, model).fingerprint());
		noStage();
	}
	@Test void rejectsKeysAndNullsWithoutChangingOutputOrLineage() throws Exception {
		var model = incremental();
		executor.materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'old' AS value", false, "original");
		for (String query : List.of("SELECT * FROM (VALUES (1,1,'a'),(1,1,'b')) t(id,part,value)",
				"SELECT NULL::int AS id, 1 AS part, 'x' AS value", "SELECT 1 AS id, 1 AS part, NULL::text AS value")) {
			assertThrows(Exception.class, () -> executor.materializeIncremental(connection, model, query, true, "changed"));
			assertEquals("old", scalar("SELECT value FROM " + executor.relation(model)));
			assertEquals("original", executor.incrementalState(connection, model).fingerprint());
			noStage();
		}
	}
	@Test void rejectsLossyValuesAndKeepsPreviousTable() throws Exception {
		for (var column : List.of(new MigrationModelColumn("v", DataType.VARCHAR, 3L, null, true),
				new MigrationModelColumn("v", DataType.DECIMAL, 5L, 2, true),
				new MigrationModelColumn("v", DataType.INT, null, null, true))) {
			var model = model(MigrationModel.Materialization.TABLE, List.of(column), List.of());
			executor.materialize(connection, model, column.dataType().isCharacter() ? "SELECT 'ok'::text AS v" : "SELECT 1 AS v");
			String bad = column.dataType().isCharacter() ? "SELECT 'abcd'::text AS v" : "SELECT 1.234::numeric AS v";
			assertThrows(Exception.class, () -> executor.materialize(connection, model, bad));
			assertEquals(1L, scalar("SELECT count(*) FROM " + executor.relation(model)));
			noStage();
		}
	}
	@Test void checksTemporalPrecisionBinaryLengthAndDeclaredConstraints() throws Exception {
		var temporal = model(MigrationModel.Materialization.TABLE,
			List.of(new MigrationModelColumn("v", DataType.TIMESTAMP, 3L, null, true)), List.of());
		executor.materialize(connection, temporal, "SELECT timestamp '2026-01-01 00:00:00.123' AS v");
		assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, temporal,
			"SELECT timestamp '2026-01-01 00:00:00.1234' AS v"));
		var binary = model(MigrationModel.Materialization.TABLE,
			List.of(new MigrationModelColumn("v", DataType.VARBINARY, 2L, null, true)), List.of());
		executor.materialize(connection, binary, "SELECT decode('0102','hex') AS v");
		assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, binary,
			"SELECT decode('010203','hex') AS v"));
		var keyed = incremental();
		assertThrows(Exception.class, () -> executor.materializeIncremental(connection, keyed,
			"SELECT * FROM (VALUES (1,1,'a'),(1,1,'b')) t(id,part,value)", false, "bad"));
		assertThrows(Exception.class, () -> executor.materializeIncremental(connection, keyed,
			"SELECT 1 AS id, 1 AS part, NULL::text AS value", false, "bad"));
		noStage();
	}
	@Test void rejectsChangedTargetSchemaAndExtraFeatures() throws Exception {
		var model = incremental();
		executor.materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'old' AS value", false, "original");
		sql("ALTER TABLE " + executor.relation(model) + " ALTER COLUMN value TYPE varchar(2) USING left(value,2)");
		executor.validateModels(connection, List.of(model));
		assertThrows(IllegalArgumentException.class, () -> executor.materializeIncremental(connection, model,
			"SELECT 1 AS id, 1 AS part, 'longer' AS value", true, "original"));
		assertEquals("ol", scalar("SELECT value FROM " + executor.relation(model)));
		sql("CREATE INDEX extra_model_index ON " + executor.relation(model) + " (value)");
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(model)));
		noStage();
	}
	@Test void rejectsDependenciesBeforeDroppingOutput() throws Exception {
		var model = incremental();
		executor.materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'old' AS value", false, "original");
		sql("CREATE VIEW " + schema + ".dependent AS SELECT * FROM " + executor.relation(model));
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(model)));
		sql("DROP VIEW " + schema + ".dependent");
		sql("CREATE TABLE " + schema + ".child (id int, part int, FOREIGN KEY (id,part) REFERENCES " + executor.relation(model) + ")");
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(model)));
		assertEquals("old", scalar("SELECT value FROM " + executor.relation(model)));
	}
	@Test void stageIsConnectionLocalAndQueryRunsOnce() throws Exception {
		var model = model(MigrationModel.Materialization.TABLE,
			List.of(new MigrationModelColumn("v", DataType.BIGINT, null, null, true),
				new MigrationModelColumn("label", DataType.VARCHAR, 10L, null, true)), List.of());
		sql("CREATE SCHEMA " + schema);
		sql("CREATE SEQUENCE " + schema + ".counter");
		executor.materialize(connection, model, "SELECT nextval('" + schema + ".counter') AS v, 'once' AS label");
		assertEquals(1L, scalar("SELECT last_value FROM " + schema + ".counter"));
		assertEquals("once", scalar("SELECT label FROM " + executor.relation(model)));
		noStage();
	}
}
