/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test;

import com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.*;
import com.sqlapp.jdbc.bulk.*;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement;

/**
 * Shared native Transform assertions for owned disposable PostgreSQL-family
 * containers. Each test works in a uniquely named schema that it drops
 * afterwards; lock and privilege tests commit and use a second connection, and
 * the privilege test creates and drops a role.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class PostgresFamilyTransformIntegrationSupport {
	@Test
	protected void commandChainRollsBackDataTestFailureAndPipelinePublishes(
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + schema + ".raw(id integer primary key, value integer)");
		sql("INSERT INTO " + schema + ".raw VALUES(1,10)");
		commit();
		String yaml = """
				models:
				  - name: stage
				    schema: %s
				    materialized: table
				    query: SELECT id,value FROM %s.raw
				  - name: fact
				    schema: %s
				    materialized: incremental
				    columns:
				      - {name: id, type: INT}
				      - {name: value, type: INT, notNull: true}
				    primaryKey: [id]
				    query: SELECT id,value FROM /*$ref*/stage
				    dataTests:
				      - expression: value >= 0
				  - name: total
				    schema: %s
				    query: SELECT SUM(value) AS value FROM /*$ref*/fact
				unitTests:
				  - name: first-build
				    model: fact
				    given:
				      stage:
				        columns: [id,value]
				        rows: [[1,10]]
				    expect:
				      rows: [[1,10]]
				""".formatted(schema, schema, schema, schema);
		var source = dataSource();
		var file = directory.resolve("models.yaml");
		java.nio.file.Files.writeString(file, yaml, java.nio.charset.StandardCharsets.UTF_8);
		for (int iteration = 0; iteration < 2; iteration++) {
			var command = new com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand();
			command.setConfigurationFile(file.toFile());
			command.setDataSource(source);
			command.setCloseDataSource(false);
			command.run();
			assertTrue(command.getResult().isSuccess());
			assertTrue(command.getResult().transactional());
			assertEquals(productName(), command.getResult().evidence().product());
			if (iteration == 0) {
				sql("UPDATE " + schema + ".raw SET value=20");
				sql("INSERT INTO " + schema + ".raw VALUES(2,30)");
				commit();
			}
		}
		assertEquals(50L, scalar("SELECT sum(value) FROM " + schema + ".fact"));
		sql("UPDATE " + schema + ".raw SET value=999");
		commit();
		java.nio.file.Files.writeString(file, yaml.replace("value >= 0", "value < 0"),
				java.nio.charset.StandardCharsets.UTF_8);
		var invalid = new com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand();
		invalid.setConfigurationFile(file.toFile());
		invalid.setDataSource(source);
		invalid.setCloseDataSource(false);
		assertThrows(RuntimeException.class, invalid::run);
		assertEquals(50L, scalar("SELECT sum(value) FROM " + schema + ".fact"));
		commit();
		java.nio.file.Files.writeString(file, yaml, java.nio.charset.StandardCharsets.UTF_8);
		java.nio.file.Files.writeString(directory.resolve("publish.yaml"), """
				formatVersion: 1
				source: work
				target: dst
				sourceSchema: %s
				tables: [fact]
				schemaMode: CREATE_MISSING
				targetPreparation: STAGED_REPLACE
				""".formatted(schema), java.nio.charset.StandardCharsets.UTF_8);
		java.nio.file.Files.writeString(directory.resolve("pipeline.yaml"),
				"formatVersion: 1\nmodels: models.yaml\npublish: publish.yaml\n",
				java.nio.charset.StandardCharsets.UTF_8);
		var target = new org.hsqldb.jdbc.JDBCDataSource();
		target.setUrl("jdbc:hsqldb:mem:" + UUID.randomUUID());
		target.setUser("SA");
		target.setPassword("");
		try {
			var pipeline = new com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand();
			pipeline.setConfigurationFile(directory.resolve("pipeline.yaml").toFile());
			pipeline.setWorkspaceDirectory(directory.resolve("runs").toFile());
			pipeline.setDataSource(source);
			pipeline.setTargetDataSource(target);
			pipeline.setCloseDataSource(false);
			pipeline.run();
			pipeline.setExpectedConfigurationFingerprint(pipeline.getConfigurationFingerprint());
			pipeline.setAllowExecution(true);
			pipeline.run();
			assertEquals(com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.Status.SUCCEEDED,
					pipeline.getReport().status());
			try (var result = target.getConnection()) {
				assertEquals(2L, scalar(result, "SELECT count(*) FROM \"fact\""));
				assertEquals(1998L, scalar(result, "SELECT sum(\"value\") FROM \"fact\""));
			}
		} finally {
			try (var result = target.getConnection(); var statement = result.createStatement()) {
				statement.execute("SHUTDOWN");
			}
		}
	}

	static final MigrationModelExecutionSettings DELETE = new MigrationModelExecutionSettings(Replacement.DELETE, null);
	protected final List<Connection> connections = new ArrayList<>();
	protected Connection connection;
	protected String schema;

	protected abstract Connection openConnection() throws SQLException;

	protected abstract javax.sql.DataSource dataSource() throws SQLException;

	protected String markerPrefix() {
		return "sqlapp-transform:1";
	}

	protected String productName() {
		return "PostgreSQL";
	}

	protected Connection open() throws SQLException {
		var opened = openConnection();
		opened.setAutoCommit(false);
		connections.add(opened);
		return opened;
	}

	@BeforeEach
	protected void connect() throws Exception {
		connection = open();
		schema = "model_" + UUID.randomUUID().toString().replace("-", "");
	}

	@AfterEach
	protected void close() throws Exception {
		for (var opened : connections) {
			try {
				if (!opened.getAutoCommit())
					opened.rollback();
			} finally {
				opened.close();
			}
		}
		connections.clear();
		try (var cleanup = openConnection()) {
			cleanup.setAutoCommit(true);
			try (var statement = cleanup.createStatement()) {
				statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
				statement.execute(
						"DO $$BEGIN IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sqlapp_model_writer') THEN"
								+ " DROP OWNED BY sqlapp_model_writer; DROP ROLE sqlapp_model_writer; END IF; END$$");
			}
		}
	}

	protected MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys) {
		return new MigrationModel(name, schema, "SELECT 1", kind, Map.of("value", "O'Reilly"), columns, keys);
	}

	protected MigrationModel view() {
		return model("Order", MigrationModel.Materialization.VIEW, List.of(), List.of());
	}

	protected MigrationModel table() {
		return model("Order", MigrationModel.Materialization.TABLE, List.of(), List.of());
	}

	protected MigrationModel declared() {
		return model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, false)),
				List.of("id"));
	}

	protected MigrationModel incremental() {
		return model("Order", MigrationModel.Materialization.INCREMENTAL,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, false),
						new MigrationModelColumn("part", DataType.INT, null, null, false),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, true)),
				List.of("id", "part"));
	}

	/** A fresh executor that has begun its run, as the Runner does. */
	protected PostgresMigrationModelExecutor begin(Connection on, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws SQLException {
		var executor = (PostgresMigrationModelExecutor) MigrationModelExecutorResolver.resolve(on);
		executor.validateModels(on, List.of(models));
		executor.beginRun(on, List.of(models), settings);
		return executor;
	}

	protected PostgresMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		return begin(connection, MigrationModelExecutionSettings.DEFAULT, models);
	}

	protected Object scalar(String sql) throws Exception {
		return scalar(connection, sql);
	}

	protected static Object scalar(Connection on, String sql) throws Exception {
		try (var statement = on.createStatement(); var rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getObject(1);
		}
	}

	protected void sql(String sql) throws Exception {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	protected String relation() {
		return schema + ".\"Order\"";
	}

	protected Object oid() throws Exception {
		return scalar("SELECT '" + relation() + "'::regclass::oid");
	}

	protected String comment() throws Exception {
		return (String) scalar("SELECT obj_description('" + relation() + "'::regclass,'pg_class')");
	}

	protected void noStage() throws Exception {
		assertEquals(0L, scalar(
				"SELECT count(*) FROM pg_class WHERE relnamespace=pg_my_temp_schema() AND relname LIKE 'sqlapp_model_%'"));
	}

	/** Commits the run, then begins the next transaction on the same connection. */
	protected void commit() throws SQLException {
		connection.commit();
	}

	@Test
	protected void buildsViewsAndTablesAndKeepsThemOnRebuild() throws Exception {
		var view = view();
		begin(view).materialize(connection, view, "SELECT /*value*/'x'::text AS name");
		assertEquals("O'Reilly", scalar("SELECT name FROM " + relation()));
		Object viewOid = oid();
		begin(view).materialize(connection, view, "SELECT 'y'::text AS name");
		assertEquals("y", scalar("SELECT name FROM " + relation()));
		assertEquals(viewOid, oid());
		assertTrue(comment().startsWith(markerPrefix() + " model=Order schema=" + schema));
		sql("DROP VIEW " + relation());
		var table = table();
		begin(table).materialize(connection, table, "SELECT 3 AS id");
		Object tableOid = oid();
		String marker = comment();
		begin(table).materialize(connection, table, "SELECT 4 AS id UNION ALL SELECT 5");
		assertEquals(2L, scalar("SELECT count(*) FROM " + relation()));
		assertEquals(tableOid, oid());
		assertEquals(marker, comment());
		begin(table).materialize(connection, table, "SELECT 6 AS id WHERE false");
		assertEquals(0L, scalar("SELECT count(*) FROM " + relation()));
		noStage();
	}

	@Test
	protected void dataOnlyRebuildKeepsIndexesGrantsCommentsAndDependentViews() throws Exception {
		for (var settings : List.of(MigrationModelExecutionSettings.DEFAULT, DELETE)) {
			var model = declared();
			begin(connection, settings, model).materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
			sql("CREATE INDEX order_value ON " + relation() + " (value)");
			sql("GRANT SELECT ON " + relation() + " TO PUBLIC");
			sql("COMMENT ON COLUMN " + relation() + ".value IS 'kept'");
			sql("CREATE VIEW " + schema + ".dependent AS SELECT * FROM " + relation());
			sql("ALTER TABLE " + relation() + " ADD CONSTRAINT value_check CHECK (value <> 'bad')");
			Object oid = oid();
			begin(connection, settings, model).materialize(connection, model, "SELECT 2 AS id, 'b'::text AS value");
			assertEquals(oid, oid());
			assertEquals("b", scalar("SELECT value FROM " + schema + ".dependent"));
			assertEquals(1L, scalar("SELECT count(*) FROM pg_indexes WHERE indexname='order_value'"));
			assertEquals(true, scalar("SELECT has_table_privilege('public', '" + relation() + "', 'SELECT')"));
			assertEquals("kept", scalar("SELECT col_description('" + relation() + "'::regclass, 2)"));
			// Extra constraints stay in force: the violation rolls the model back.
			var executor = begin(connection, settings, model);
			assertThrows(SQLException.class,
					() -> executor.materialize(connection, model, "SELECT 3 AS id, 'bad'::text AS value"));
			assertEquals("b", scalar("SELECT value FROM " + relation()));
			noStage();
			connection.rollback();
		}
	}

	@Test
	protected void refusesStructureKindAndUnmanagedOutputsWithoutChanges() throws Exception {
		var view = view();
		begin(view).materialize(connection, view, "SELECT 1 AS id");
		var executor = begin(view);
		var incompatible = assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, view, "SELECT 'x'::text AS id"));
		assertTrue(incompatible.getMessage().contains("not supported yet"));
		assertEquals(1, scalar("SELECT id FROM " + relation()));
		var table = table();
		assertTrue(assertThrows(IllegalArgumentException.class, () -> begin(table)).getMessage()
				.contains("changing the kind"));
		sql("DROP VIEW " + relation());

		begin(table).materialize(connection, table, "SELECT 1 AS id");
		var undeclared = begin(table);
		assertThrows(IllegalArgumentException.class,
				() -> undeclared.materialize(connection, table, "SELECT 1 AS id, 2 AS extra"));
		assertThrows(IllegalArgumentException.class, () -> begin(declared()));
		assertEquals(1, scalar("SELECT id FROM " + relation()));

		sql("COMMENT ON TABLE " + relation() + " IS 'user comment'");
		var unmanaged = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(unmanaged.getMessage().contains("no management marker"));
		assertEquals("user comment", comment());
		sql("COMMENT ON TABLE " + relation() + " IS '" + markerPrefix() + " model=Other schema=" + schema
				+ " relation=Other'");
		assertTrue(assertThrows(IllegalArgumentException.class, () -> begin(table)).getMessage()
				.contains("renamed or moved"));
		noStage();
	}

	@Test
	protected void refusesIncomingForeignKeysAndUnsupportedWriteEffects() throws Exception {
		var model = declared();
		for (String feature : List.of("CREATE TABLE %s.child (id int REFERENCES %s (id))",
				"ALTER TABLE %2$s ADD COLUMN parent int REFERENCES %2$s (id)",
				"CREATE FUNCTION %1$s.noop() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END';"
						+ " CREATE TRIGGER t BEFORE INSERT ON %2$s FOR EACH ROW EXECUTE PROCEDURE %1$s.noop()",
				"ALTER TABLE %2$s ENABLE ROW LEVEL SECURITY", "CREATE TABLE %1$s.inherited () INHERITS (%2$s)",
				"ALTER TABLE %2$s ADD COLUMN serial_id serial",
				"ALTER TABLE %2$s ADD COLUMN generated_id int GENERATED ALWAYS AS IDENTITY")) {
			begin(model).materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
			connection.commit();
			sql(feature.formatted(schema, relation()));
			var refused = assertThrows(IllegalArgumentException.class, () -> begin(model), feature);
			assertTrue(refused.getMessage().contains("nothing was changed"), refused.getMessage());
			assertEquals("a", scalar("SELECT value FROM " + relation()));
			connection.rollback();
			sql("DROP SCHEMA " + schema + " CASCADE");
			connection.commit();
		}
		// A foreign key from the output to another table is allowed.
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + schema + ".parent (id int PRIMARY KEY)");
		sql("INSERT INTO " + schema + ".parent VALUES (1), (2)");
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
		sql("ALTER TABLE " + relation() + " ADD FOREIGN KEY (id) REFERENCES " + schema + ".parent");
		begin(model).materialize(connection, model, "SELECT 2 AS id, 'b'::text AS value");
		assertEquals(2, scalar("SELECT id FROM " + relation()));
	}

	@Test
	protected void mergesCompositeKeysAndRecordsLineageOnlyWhenItChanges() throws Exception {
		var model = incremental();
		begin(model).materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'old' AS value", false,
				"lineage");
		String marker = comment();
		begin(model).materializeIncremental(connection, model,
				"SELECT * FROM (VALUES (1,1,'new'),(1,2,'added')) t(id,part,value)", true, "lineage");
		begin(model).materializeIncremental(connection, model,
				"SELECT 1 AS id, 1 AS part, 'empty' AS value WHERE false", true, "lineage");
		assertEquals(2L, scalar("SELECT count(*) FROM " + relation()));
		assertEquals("new", scalar("SELECT value FROM " + relation() + " WHERE part=1"));
		var executor = begin(model);
		assertEquals("lineage", executor.incrementalState(connection, model).fingerprint());
		Object oid = oid();
		executor.materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'same' AS value", false,
				"lineage");
		assertEquals(marker, comment());
		begin(model).materializeIncremental(connection, model, "SELECT 2 AS id, 3 AS part, 'reset' AS value", false,
				"new-lineage");
		assertEquals(1L, scalar("SELECT count(*) FROM " + relation()));
		assertEquals(oid, oid());
		assertEquals("new-lineage", begin(model).incrementalState(connection, model).fingerprint());
		// fullRefresh does not migrate structure.
		sql("ALTER TABLE " + relation() + " ALTER COLUMN value TYPE varchar(20)");
		assertThrows(IllegalArgumentException.class, () -> begin(model));
		noStage();
	}

	@Test
	protected void rejectsKeysNullsAndLossyValuesWithoutChangingOutputOrLineage() throws Exception {
		var model = incremental();
		begin(model).materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'old' AS value", false,
				"original");
		for (String query : List.of("SELECT * FROM (VALUES (1,1,'a'),(1,1,'b')) t(id,part,value)",
				"SELECT NULL::int AS id, 1 AS part, 'x' AS value", "SELECT 1 AS id, 1 AS part, NULL::text AS value",
				"SELECT 1 AS id, 1 AS part, 'much too long' AS value")) {
			var executor = begin(model);
			assertThrows(Exception.class,
					() -> executor.materializeIncremental(connection, model, query, true, "original"));
			assertThrows(Exception.class,
					() -> executor.materializeIncremental(connection, model, query, false, "changed"));
			assertEquals("old", scalar("SELECT value FROM " + relation()));
			assertEquals("original", executor.incrementalState(connection, model).fingerprint());
			noStage();
		}
		for (var column : List.of(new MigrationModelColumn("v", DataType.DECIMAL, 5L, 2, true),
				new MigrationModelColumn("v", DataType.TIMESTAMP, 3L, null, true),
				new MigrationModelColumn("v", DataType.VARBINARY, 2L, null, true))) {
			var typed = model("Typed" + column.dataType(), MigrationModel.Materialization.TABLE, List.of(column),
					List.of());
			String bad = switch (column.dataType()) {
			case DECIMAL -> "SELECT 1.234::numeric AS v";
			case TIMESTAMP -> "SELECT timestamp '2026-01-01 00:00:00.1234' AS v";
			default -> "SELECT decode('010203','hex') AS v";
			};
			var executor = begin(typed);
			assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, typed, bad));
			assertEquals(0L, scalar("SELECT count(*) FROM pg_class WHERE relname='" + typed.name() + "'"));
		}
	}

	@Test
	protected void nonOwnerReusesOutputsWithDataPrivilegesOnly() throws Exception {
		var model = incremental();
		var view = model("Report", MigrationModel.Materialization.VIEW, List.of(), List.of());
		begin(model, view).materializeIncremental(connection, model, "SELECT 1 AS id, 1 AS part, 'a' AS value", false,
				"lineage");
		sql("CREATE ROLE sqlapp_model_writer");
		sql("GRANT USAGE ON SCHEMA " + schema + " TO sqlapp_model_writer");
		sql("GRANT SELECT, INSERT, UPDATE, DELETE ON " + relation() + " TO sqlapp_model_writer");
		begin(view).materialize(connection, view, "SELECT 1 AS id");
		commit();
		var writer = open();
		try (var statement = writer.createStatement()) {
			statement.execute("SET ROLE sqlapp_model_writer");
		}
		// Unchanged lineage: rows only, no comment.
		begin(writer, DELETE, model).materializeIncremental(writer, model, "SELECT 1 AS id, 1 AS part, 'b' AS value",
				true, "lineage");
		begin(writer, DELETE, model).materializeIncremental(writer, model, "SELECT 2 AS id, 1 AS part, 'c' AS value",
				false, "lineage");
		assertEquals("c", scalar(writer, "SELECT value FROM " + relation()));
		var truncate = assertThrows(IllegalArgumentException.class,
				() -> begin(writer, MigrationModelExecutionSettings.DEFAULT, model).materializeIncremental(writer,
						model, "SELECT 3 AS id, 1 AS part, 'd' AS value", false, "lineage"));
		assertTrue(truncate.getMessage().contains("DELETE replacement"));
		var lineage = assertThrows(IllegalArgumentException.class, () -> begin(writer, DELETE, model)
				.materializeIncremental(writer, model, "SELECT 3 AS id, 1 AS part, 'd' AS value", false, "changed"));
		assertTrue(lineage.getMessage().contains("owner"));
		assertThrows(IllegalArgumentException.class,
				() -> begin(writer, DELETE, view).materialize(writer, view, "SELECT 2 AS id"));
		assertEquals("c", scalar(writer, "SELECT value FROM " + relation()));
		writer.rollback();
	}

	@Test
	protected void outputLocksExcludeRunsAcrossConnectionsAndSchemaSpellings() throws Exception {
		var model = declared();
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
		commit();
		var executor = begin(model);
		executor.materialize(connection, model, "SELECT 2 AS id, 'b'::text AS value");
		var other = open();
		try (var statement = other.createStatement()) {
			statement.execute("SET search_path TO " + schema);
		}
		var unqualified = new MigrationModel("Order", null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				model.columns(), model.primaryKey());
		var quick = new MigrationModelExecutionSettings(Replacement.TRUNCATE, Duration.ofMillis(200));
		long started = System.nanoTime();
		var locked = assertThrows(IllegalStateException.class, () -> begin(other, quick, unqualified));
		assertTrue(locked.getMessage().contains("Another sqlapp Transform run"));
		assertTrue(Duration.ofNanos(System.nanoTime() - started).toMillis() < 3000);
		other.rollback();
		// A different output does not contend.
		var different = model("Other", MigrationModel.Materialization.TABLE, List.of(), List.of());
		begin(other, quick, different);
		other.rollback();
		// TRUNCATE holds its lock until the run ends: readers wait and time out.
		try (var statement = other.createStatement()) {
			statement.execute("SET lock_timeout = '200ms'");
			assertThrows(SQLException.class, () -> statement.executeQuery("SELECT count(*) FROM " + relation()));
		}
		other.rollback();
		connection.rollback();
		// With DELETE, snapshot readers keep seeing the committed rows.
		begin(connection, DELETE, model).materialize(connection, model, "SELECT 3 AS id, 'c'::text AS value");
		assertEquals("a", scalar(other, "SELECT value FROM " + relation()));
		connection.commit();
		other.commit();
		assertEquals("c", scalar(other, "SELECT value FROM " + relation()));
	}

	@Test
	protected void defaultLockTimeoutIsThreeSecondsAndReportedInEvidence() throws Exception {
		var model = declared();
		var executor = begin(model);
		assertEquals("3s", scalar("SHOW lock_timeout"));
		var evidence = executor.transactionEvidence(connection);
		assertEquals(productName(), evidence.product());
		assertEquals(3000L, evidence.lockTimeoutMillis());
		assertEquals(Replacement.TRUNCATE, evidence.replacement());
		int major = connection.getMetaData().getDatabaseMajorVersion();
		assertEquals(major >= 13 ? "xid8" : "bigint", evidence.transactionIdType());
		executor.materialize(connection, model, "SELECT 1 AS id, 'a'::text AS value");
		var observer = open();
		observer.setAutoCommit(true);
		assertEquals("in progress", scalar(observer, evidence.statusQuery()));
		connection.commit();
		assertEquals("committed", scalar(observer, evidence.statusQuery()));
		connection.rollback();
		var rolledBack = begin(model);
		var second = rolledBack.transactionEvidence(connection);
		rolledBack.materialize(connection, model, "SELECT 2 AS id, 'b'::text AS value");
		connection.rollback();
		assertEquals("aborted", scalar(observer, second.statusQuery()));
		// Session setting is restored after the transaction.
		assertNotEquals("3s", scalar("SHOW lock_timeout"));
	}

	@Test
	protected void laterFailureRollsBackOutputsAndNewMarkers() throws Exception {
		var first = declared();
		var second = model("Second", MigrationModel.Materialization.TABLE, List.of(), List.of());
		var executor = begin(first, second);
		executor.materialize(connection, first, "SELECT 1 AS id, 'a'::text AS value");
		assertThrows(SQLException.class, () -> executor.materialize(connection, second, "SELECT 1/0 AS id"));
		connection.rollback();
		assertNull(scalar("SELECT to_regclass('" + relation() + "')"));
		noStage();
	}

	@Test
	protected void buildsRequireBeginRun() throws Exception {
		var executor = MigrationModelExecutorResolver.resolve(connection);
		var model = declared();
		executor.validateModels(connection, List.of(model));
		assertThrows(IllegalStateException.class,
				() -> executor.materialize(connection, model, "SELECT 1 AS id, 'a' AS value"));
	}
}
