/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.model;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.*;
import com.sqlapp.jdbc.bulk.*;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement;

/**
 * Opt in only against a disposable PostgreSQL database. Each test works in a
 * uniquely named schema that it drops afterwards; lock and privilege tests
 * commit and use a second connection, and the privilege test creates and drops
 * a role.
 */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_POSTGRES_MODELS_URL", matches = ".+")
class PostgresMigrationModelIntegrationTest {
	static final MigrationModelExecutionSettings DELETE = new MigrationModelExecutionSettings(Replacement.DELETE, null);
	final List<Connection> connections = new ArrayList<>();
	Connection connection;
	String schema;

	Connection open() throws SQLException {
		var opened = DriverManager.getConnection(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_URL"),
				System.getenv("SQLAPP_TEST_POSTGRES_MODELS_USER"),
				System.getenv("SQLAPP_TEST_POSTGRES_MODELS_PASSWORD"));
		opened.setAutoCommit(false);
		connections.add(opened);
		return opened;
	}

	@BeforeEach
	void connect() throws Exception {
		connection = open();
		schema = "model_" + UUID.randomUUID().toString().replace("-", "");
	}

	@AfterEach
	void close() throws Exception {
		for (var opened : connections) {
			try {
				if (!opened.getAutoCommit())
					opened.rollback();
			} finally {
				opened.close();
			}
		}
		try (var cleanup = open()) {
			cleanup.setAutoCommit(true);
			try (var statement = cleanup.createStatement()) {
				statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
				statement.execute(
						"DO $$BEGIN IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname='sqlapp_model_writer') THEN"
								+ " DROP OWNED BY sqlapp_model_writer; DROP ROLE sqlapp_model_writer; END IF; END$$");
			}
		}
	}

	MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys) {
		return new MigrationModel(name, schema, "SELECT 1", kind, Map.of("value", "O'Reilly"), columns, keys);
	}

	MigrationModel view() {
		return model("Order", MigrationModel.Materialization.VIEW, List.of(), List.of());
	}

	MigrationModel table() {
		return model("Order", MigrationModel.Materialization.TABLE, List.of(), List.of());
	}

	MigrationModel declared() {
		return model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, false)),
				List.of("id"));
	}

	MigrationModel incremental() {
		return model("Order", MigrationModel.Materialization.INCREMENTAL,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, false),
						new MigrationModelColumn("part", DataType.INT, null, null, false),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, true)),
				List.of("id", "part"));
	}

	/** A fresh executor that has begun its run, as the Runner does. */
	PostgresMigrationModelExecutor begin(Connection on, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws SQLException {
		var executor = (PostgresMigrationModelExecutor) MigrationModelExecutorResolver.resolve(on);
		executor.validateModels(on, List.of(models));
		executor.beginRun(on, List.of(models), settings);
		return executor;
	}

	PostgresMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		return begin(connection, MigrationModelExecutionSettings.DEFAULT, models);
	}

	Object scalar(String sql) throws Exception {
		return scalar(connection, sql);
	}

	static Object scalar(Connection on, String sql) throws Exception {
		try (var statement = on.createStatement(); var rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getObject(1);
		}
	}

	void sql(String sql) throws Exception {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	String relation() {
		return schema + ".\"Order\"";
	}

	Object oid() throws Exception {
		return scalar("SELECT '" + relation() + "'::regclass::oid");
	}

	String comment() throws Exception {
		return (String) scalar("SELECT obj_description('" + relation() + "'::regclass,'pg_class')");
	}

	void noStage() throws Exception {
		assertEquals(0L, scalar(
				"SELECT count(*) FROM pg_class WHERE relnamespace=pg_my_temp_schema() AND relname LIKE 'sqlapp_model_%'"));
	}

	/** Commits the run, then begins the next transaction on the same connection. */
	void commit() throws SQLException {
		connection.commit();
	}

	@Test
	void buildsViewsAndTablesAndKeepsThemOnRebuild() throws Exception {
		var view = view();
		begin(view).materialize(connection, view, "SELECT /*value*/'x'::text AS name");
		assertEquals("O'Reilly", scalar("SELECT name FROM " + relation()));
		Object viewOid = oid();
		begin(view).materialize(connection, view, "SELECT 'y'::text AS name");
		assertEquals("y", scalar("SELECT name FROM " + relation()));
		assertEquals(viewOid, oid());
		assertTrue(comment().startsWith("sqlapp-transform:1 model=Order schema=" + schema));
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
	void dataOnlyRebuildKeepsIndexesGrantsCommentsAndDependentViews() throws Exception {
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
	void refusesStructureKindAndUnmanagedOutputsWithoutChanges() throws Exception {
		var view = view();
		begin(view).materialize(connection, view, "SELECT 1 AS id");
		var executor = begin(view);
		var incompatible = assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, view, "SELECT 'x'::text AS id"));
		assertTrue(incompatible.getMessage().contains("rebuildStructure"), incompatible.getMessage());
		assertEquals(1, scalar("SELECT id FROM " + relation()));
		var table = table();
		var kind = assertThrows(IllegalArgumentException.class, () -> begin(table)).getMessage();
		assertTrue(kind.contains("builds a table") && kind.contains("rebuildStructure"), kind);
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
		sql("COMMENT ON TABLE " + relation() + " IS 'sqlapp-transform:1 model=Other schema=" + schema
				+ " relation=Other'");
		assertTrue(assertThrows(IllegalArgumentException.class, () -> begin(table)).getMessage()
				.contains("renamed or moved"));
		noStage();
	}

	@Test
	void refusesIncomingForeignKeysAndUnsupportedWriteEffects() throws Exception {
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
	void mergesCompositeKeysAndRecordsLineageOnlyWhenItChanges() throws Exception {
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
	void rejectsKeysNullsAndLossyValuesWithoutChangingOutputOrLineage() throws Exception {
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
	void nonOwnerReusesOutputsWithDataPrivilegesOnly() throws Exception {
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
	void outputLocksExcludeRunsAcrossConnectionsAndSchemaSpellings() throws Exception {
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
	void defaultLockTimeoutIsThreeSecondsAndReportedInEvidence() throws Exception {
		var model = declared();
		var executor = begin(model);
		assertEquals("3s", scalar("SHOW lock_timeout"));
		var evidence = executor.transactionEvidence(connection);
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
	void laterFailureRollsBackOutputsAndNewMarkers() throws Exception {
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
	void buildsRequireBeginRun() throws Exception {
		var executor = MigrationModelExecutorResolver.resolve(connection);
		var model = declared();
		executor.validateModels(connection, List.of(model));
		assertThrows(IllegalStateException.class,
				() -> executor.materialize(connection, model, "SELECT 1 AS id, 'a' AS value"));
	}

	@Test
	void modelWithoutSchemaIsResolvedOnlyInCurrentSchema() throws Exception {
		String other = schema + "_b";
		var unqualified = new MigrationModel("Order", null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(), List.of());
		try {
			sql("CREATE SCHEMA " + schema);
			sql("CREATE SCHEMA " + other);
			sql("SET LOCAL search_path TO " + other);
			begin(unqualified).materialize(connection, unqualified, "SELECT 1 AS id");
			connection.commit();
			// The managed table later on the search_path is not current_schema(), so it
			// is neither taken over nor locked under another key: a new table is built.
			sql("SET LOCAL search_path TO " + schema + ", " + other);
			begin(unqualified).materialize(connection, unqualified, "SELECT 2 AS id");
			assertEquals(2, scalar("SELECT id FROM " + schema + ".\"Order\""));
			assertEquals(1, scalar("SELECT id FROM " + other + ".\"Order\""));
		} finally {
			connection.rollback();
			sql("DROP SCHEMA IF EXISTS " + other + " CASCADE");
			connection.commit();
		}
	}

	@Test
	void modelWithoutSchemaIsNotShadowedByATemporaryTable() throws Exception {
		var unqualified = new MigrationModel("Order", null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(), List.of());
		sql("CREATE SCHEMA " + schema);
		sql("SET search_path TO " + schema);
		begin(unqualified).materialize(connection, unqualified, "SELECT 1 AS id");
		connection.commit();
		sql("CREATE TEMP TABLE \"Order\" (id integer)");
		begin(unqualified).materialize(connection, unqualified, "SELECT 2 AS id");
		assertEquals(2, scalar("SELECT id FROM " + schema + ".\"Order\""));
		assertEquals(0L, scalar("SELECT count(*) FROM pg_temp.\"Order\""));
	}

	@Test
	void foreignKeyAddedAfterBeginRunStopsRowReplacement() throws Exception {
		var model = declared();
		sql("CREATE SCHEMA " + schema);
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'a' AS value");
		connection.commit();
		var executor = begin(connection, DELETE, model);
		var other = open();
		other.setAutoCommit(true);
		try (var statement = other.createStatement()) {
			statement.execute("CREATE TABLE " + schema + ".child (id integer REFERENCES " + schema
					+ ".\"Order\" (id) ON DELETE CASCADE)");
		}
		var failure = assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, model, "SELECT 2 AS id, 'b' AS value"));
		assertTrue(failure.getMessage().contains("foreign key"), failure.getMessage());
		connection.rollback();
		assertEquals(1, scalar("SELECT id FROM " + schema + ".\"Order\""));
	}

	// ------------------------------------------------------------ structural
	// rebuild

	static final MigrationModelExecutionSettings REBUILD = new MigrationModelExecutionSettings(Replacement.AUTO, null,
			true);

	MigrationModel named(String name, MigrationModel.Materialization kind, MigrationModelColumn... columns) {
		return new MigrationModel(name, schema, "SELECT 1", kind, Map.of(), List.of(columns),
				columns.length == 0 ? List.of() : List.of(columns[0].name()));
	}

	static MigrationModelColumn column(String name) {
		return new MigrationModelColumn(name, DataType.INT, null, null, true);
	}

	/** Reviews and begins a run with structural rebuilds, as the Runner does. */
	PostgresMigrationModelExecutor rebuild(List<String> review, MigrationModel... models) throws SQLException {
		var executor = (PostgresMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		review.addAll(executor.reviewModels(connection, List.of(models), REBUILD));
		executor.beginRun(connection, List.of(models), REBUILD);
		return executor;
	}

	/** TABLE a -> VIEW v -> TABLE b, with a VIEW w on b, built in plan order. */
	void buildChain(PostgresMigrationModelExecutor executor, MigrationModel a, MigrationModel v, MigrationModel b,
			MigrationModel w, String aSql) throws SQLException {
		executor.materialize(connection, a, aSql);
		executor.materialize(connection, v, "SELECT * FROM " + schema + ".a");
		executor.materialize(connection, b, "SELECT id FROM " + schema + ".v");
		executor.materialize(connection, w, "SELECT id FROM " + schema + ".b");
	}

	@Test
	void rebuildsAChangedTableAndRecreatesDependentViewsInPlanOrder() throws Exception {
		var a = named("a", MigrationModel.Materialization.TABLE, column("id"));
		var v = named("v", MigrationModel.Materialization.VIEW);
		var b = named("b", MigrationModel.Materialization.TABLE);
		var w = named("w", MigrationModel.Materialization.VIEW);
		buildChain(begin(a, v, b, w), a, v, b, w, "SELECT 1 AS id");
		sql("CREATE VIEW " + schema + ".v2 AS SELECT id FROM " + schema + ".v");
		sql("COMMENT ON VIEW " + schema + ".v2 IS 'sqlapp-transform:1 model=v2 schema=" + schema + " relation=v2'");
		sql("CREATE INDEX a_extra ON " + schema + ".a (id)");
		sql("GRANT SELECT ON " + schema + ".v TO PUBLIC");
		commit();
		Object bOid = scalar("SELECT '" + schema + ".b'::regclass::oid");

		// Without the option the changed declaration is refused before any change.
		var a2 = named("a", MigrationModel.Materialization.TABLE, column("id"), column("extra"));
		var v2 = named("v2", MigrationModel.Materialization.VIEW);
		var refused = assertThrows(IllegalArgumentException.class, () -> begin(a2, v, b, w, v2));
		assertTrue(refused.getMessage().contains("rebuildStructure"), refused.getMessage());
		connection.rollback();

		// A managed dependent view outside the selection refuses the rebuild.
		var outside = assertThrows(IllegalArgumentException.class, () -> rebuild(new ArrayList<>(), a2, v, b, w));
		assertTrue(outside.getMessage().contains("v2") && outside.getMessage().contains("not selected"),
				outside.getMessage());
		connection.rollback();
		assertEquals(1L, scalar("SELECT count(*) FROM pg_indexes WHERE indexname='a_extra'"));

		List<String> review = new ArrayList<>();
		var executor = rebuild(review, a2, v, v2, b, w);
		assertEquals(1, review.size(), review.toString());
		// Deepest first: v2 reads v.
		assertTrue(review.get(0).contains("recreates views [\"" + schema + "\".\"v2\", \"" + schema + "\".\"v\"]"),
				review.get(0));
		assertTrue(review.get(0).contains("a_extra") && review.get(0).contains("privileges on " + schema + ".v"),
				review.get(0));
		executor.materialize(connection, a2, "SELECT 2 AS id, 3 AS extra");
		assertTrue(executor.buildNote(a2).startsWith("rebuilt "), executor.buildNote(a2));
		assertTrue(executor.buildNote(a2).contains("a_extra"), executor.buildNote(a2));
		// The views are gone until their turn in the plan.
		assertNull(scalar("SELECT to_regclass('" + schema + ".v')"));
		executor.materialize(connection, v, "SELECT * FROM " + schema + ".a");
		executor.materialize(connection, v2, "SELECT id FROM " + schema + ".v");
		executor.materialize(connection, b, "SELECT id FROM " + schema + ".v");
		executor.materialize(connection, w, "SELECT id FROM " + schema + ".b");
		commit();
		assertEquals(3, scalar("SELECT extra FROM " + schema + ".v"));
		assertEquals(2, scalar("SELECT id FROM " + schema + ".v2"));
		assertEquals(2, scalar("SELECT id FROM " + schema + ".w"));
		// b is a table that reads v by data, not by catalog dependency: kept, rows
		// replaced.
		assertEquals(bOid, scalar("SELECT '" + schema + ".b'::regclass::oid"));
		assertEquals(0L, scalar("SELECT count(*) FROM pg_indexes WHERE indexname='a_extra'"));
		assertEquals(false, scalar("SELECT has_table_privilege('public', '" + schema + ".v', 'SELECT')"));
		assertTrue(((String) scalar("SELECT obj_description('" + schema + ".v2'::regclass, 'pg_class')"))
				.startsWith("sqlapp-transform:1 model=v2"));
		assertEquals(List.of("id", "extra"),
				List.of((String[]) ((java.sql.Array) scalar("SELECT array_agg(attname::text ORDER BY attnum) FROM"
						+ " pg_attribute WHERE attrelid='" + schema + ".a'::regclass AND attnum>0")).getArray()));
		noStage();
	}

	@Test
	void rebuildsKindChangesAndIncompatibleViewsAndRollsBackWithTheRun() throws Exception {
		var t = named("t", MigrationModel.Materialization.VIEW);
		var u = named("u", MigrationModel.Materialization.VIEW);
		var executor = begin(t, u);
		executor.materialize(connection, t, "SELECT 1 AS id");
		executor.materialize(connection, u, "SELECT id FROM " + schema + ".t");
		commit();

		// Incompatible replacement of t, found while building it.
		var refused = begin(t, u);
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> refused.materialize(connection, t, "SELECT 'x'::text AS id")).getMessage()
				.contains("rebuildStructure"));
		connection.rollback();
		executor = rebuild(new ArrayList<>(), t, u);
		executor.materialize(connection, t, "SELECT 'x'::text AS id");
		executor.materialize(connection, u, "SELECT id FROM " + schema + ".t");
		commit();
		assertEquals("x", scalar("SELECT id FROM " + schema + ".u"));

		// VIEW t becomes a TABLE; u is recreated on it. A later failure rolls all back.
		var table = named("t", MigrationModel.Materialization.TABLE);
		List<String> review = new ArrayList<>();
		executor = rebuild(review, table, u);
		assertEquals(1, review.size(), review.toString());
		executor.materialize(connection, table, "SELECT 'y'::text AS id");
		var failing = executor;
		assertThrows(SQLException.class,
				() -> failing.materialize(connection, u, "SELECT missing FROM " + schema + ".t"));
		connection.rollback();
		assertEquals("v", scalar("SELECT relkind::text FROM pg_class WHERE oid='" + schema + ".t'::regclass"));
		assertEquals("x", scalar("SELECT id FROM " + schema + ".u"));

		executor = rebuild(new ArrayList<>(), table, u);
		executor.materialize(connection, table, "SELECT 'y'::text AS id");
		executor.materialize(connection, u, "SELECT id FROM " + schema + ".t");
		commit();
		assertEquals("r", scalar("SELECT relkind::text FROM pg_class WHERE oid='" + schema + ".t'::regclass"));
		assertEquals("y", scalar("SELECT id FROM " + schema + ".u"));

		// And back: TABLE t becomes a VIEW; undeclared table columns change too.
		executor = rebuild(new ArrayList<>(), t, u);
		executor.materialize(connection, t, "SELECT 'z'::text AS id");
		executor.materialize(connection, u, "SELECT id FROM " + schema + ".t");
		commit();
		assertEquals("v", scalar("SELECT relkind::text FROM pg_class WHERE oid='" + schema + ".t'::regclass"));
		var plain = named("p", MigrationModel.Materialization.TABLE);
		begin(plain).materialize(connection, plain, "SELECT 1 AS id");
		commit();
		var undeclared = begin(plain);
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> undeclared.materialize(connection, plain, "SELECT 1 AS id, 2 AS extra")).getMessage()
				.contains("rebuildStructure"));
		connection.rollback();
		executor = rebuild(new ArrayList<>(), plain);
		executor.materialize(connection, plain, "SELECT 1 AS id, 2 AS extra");
		assertTrue(executor.buildNote(plain).startsWith("rebuilt "), executor.buildNote(plain));
		commit();
		assertEquals(2, scalar("SELECT extra FROM " + schema + ".p"));
		noStage();
	}

	@Test
	void rebuildRefusesDependentsItDoesNotManage() throws Exception {
		var a = named("a", MigrationModel.Materialization.TABLE, column("id"));
		begin(a).materialize(connection, a, "SELECT 1 AS id");
		commit();
		var a2 = named("a", MigrationModel.Materialization.TABLE, column("id"), column("extra"));
		for (String dependent : List.of("CREATE VIEW %s.plain AS SELECT id FROM %s.a",
				"CREATE MATERIALIZED VIEW %s.mat AS SELECT id FROM %s.a",
				"CREATE FUNCTION %s.f(x %s.a) RETURNS int LANGUAGE sql AS 'SELECT 1'",
				"CREATE TABLE %s.typed (x %s.a)")) {
			sql(dependent.formatted(schema, schema));
			commit();
			var failure = assertThrows(IllegalArgumentException.class, () -> rebuild(new ArrayList<>(), a2));
			assertTrue(failure.getMessage().contains("refused"), failure.getMessage());
			connection.rollback();
			assertEquals(1L, scalar("SELECT count(*) FROM pg_attribute WHERE attrelid='" + schema
					+ ".a'::regclass AND attnum>0 AND NOT attisdropped"));
			String drop = dependent.startsWith("CREATE VIEW") ? "DROP VIEW %s.plain"
					: dependent.startsWith("CREATE MAT") ? "DROP MATERIALIZED VIEW %s.mat"
							: dependent.startsWith("CREATE FUNCTION") ? "DROP FUNCTION %s.f" : "DROP TABLE %s.typed";
			sql(drop.formatted(schema));
			commit();
		}
		// Products built on this executor have not verified rebuilds.
		var derived = new PostgresMigrationModelExecutor(
				com.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL100) {
		};
		assertTrue(
				assertThrows(IllegalArgumentException.class, () -> derived.beginRun(connection, List.of(a2), REBUILD))
						.getMessage().contains("not supported"));
	}

	@Test
	void derivedProductsRejectTreeSteps() throws Exception {
		var derived = new PostgresMigrationModelExecutor(
				com.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL100) {
		};
		var step = new MigrationTreeStep("step", "1", List.of(), List.of(MigrationTreeStep.TableName.of(schema, "t")),
				MigrationTreeStep.Replacement.APPEND, List.of(new com.sqlapp.data.schemas.Table("t")), (s, c) -> {
				});
		var failure = assertThrows(IllegalArgumentException.class,
				() -> derived.beginRun(connection, List.of(), List.of(step), MigrationModelExecutionSettings.DEFAULT));
		assertTrue(failure.getMessage().contains("Tree steps"), failure.getMessage());
	}
}
