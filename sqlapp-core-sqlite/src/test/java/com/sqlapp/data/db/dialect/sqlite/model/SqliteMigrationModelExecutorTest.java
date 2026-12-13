/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlite.model;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.sqlite.Function;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class SqliteMigrationModelExecutorTest {
	private Connection open() throws SQLException {
		return DriverManager.getConnection("jdbc:sqlite::memory:");
	}

	private MigrationModel model(MigrationModel.Materialization kind) {
		return new MigrationModel("Order", null, "SELECT 1 AS id,'one' AS label", kind, Map.of(),
				kind == MigrationModel.Materialization.VIEW ? List.of()
						: List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
								new MigrationModelColumn("label", DataType.VARCHAR, 8L, null, false)),
				kind == MigrationModel.Materialization.VIEW ? List.of() : List.of("id"));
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
			c.setAutoCommit(true);
		}
	}

	@Test
	void resolvesAndRefreshesWithoutReplacingTheTableOrDependents() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.TABLE);
			run(c, List.of(m), e -> {
				assertInstanceOf(SqliteMigrationModelExecutor.class, e);
				assertTrue(e.supportsTransactions());
				e.materialize(c, m, m.sql());
			});
			Object definition = scalar(c, "SELECT sql FROM sqlite_schema WHERE name='Order'");
			sql(c, "CREATE VIEW dependent AS SELECT * FROM \"Order\"");
			sql(c, "CREATE INDEX extra ON \"Order\"(label)");
			run(c, List.of(m), e -> e.materialize(c, m, "SELECT 2 AS id,'two' AS label"));
			assertEquals(2, number(c, "SELECT id FROM dependent"));
			assertEquals(definition, scalar(c, "SELECT sql FROM sqlite_schema WHERE name='Order'"));
			assertEquals(1, number(c, "SELECT count(*) FROM sqlite_schema WHERE name='extra'"));
			assertEquals(0, number(c, "SELECT count(*) FROM temp.sqlite_schema WHERE name LIKE '_sqlapp_stage_%'"));
		}
	}

	@Test
	void viewsRetainDependenciesAndInvalidDefinitionsRollBack() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.VIEW);
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			sql(c, "CREATE VIEW child AS SELECT * FROM \"Order\"");
			run(c, List.of(m), e -> e.materialize(c, m, "SELECT 3 AS id,'three' AS label"));
			assertEquals(3, number(c, "SELECT id FROM child"));
			assertThrows(SQLException.class,
					() -> run(c, List.of(m), e -> e.materialize(c, m, "SELECT * FROM missing")));
			assertEquals(3, number(c, "SELECT id FROM child"));
		}
	}

	@Test
	void inferredAnyColumnsPreserveMixedStorageClassesAndEmptyFirstBuild() throws Exception {
		try (var c = open()) {
			var m = new MigrationModel("mixed", "SELECT NULL AS value WHERE 0", MigrationModel.Materialization.TABLE);
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			run(c, List.of(m), e -> e.materialize(c, m,
					"SELECT '000123' AS value UNION ALL SELECT 123 UNION ALL SELECT X'000100' UNION ALL SELECT 1.25 UNION ALL SELECT NULL"));
			assertEquals("text,integer,blob,real,null", scalar(c, "SELECT group_concat(typeof(value)) FROM mixed"));
			assertEquals("000123", scalar(c, "SELECT value FROM mixed LIMIT 1"));
			assertEquals("000100", scalar(c, "SELECT hex(value) FROM mixed WHERE typeof(value)='blob'"));
		}
	}

	@Test
	void incrementalMergesAndFullRefreshUpdateLineageAtomically() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.INCREMENTAL);
			run(c, List.of(m), e -> e.materializeIncremental(c, m, m.sql(), false, "one"));
			run(c, List.of(m), e -> {
				assertEquals("one", e.incrementalState(c, m).fingerprint());
				e.materializeIncremental(c, m, "SELECT 1 AS id,'changed' AS label UNION ALL SELECT 2,'two'", true,
						"one");
			});
			assertEquals(2, number(c, "SELECT count(*) FROM \"Order\""));
			assertEquals("changed", scalar(c, "SELECT label FROM \"Order\" WHERE id=1"));
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(m), e -> e.materializeIncremental(c, m, m.sql(), true, "changed")));
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materializeIncremental(c, m,
					"SELECT 1 AS id,'a' AS label UNION ALL SELECT 1,'b'", false, "new")));
			assertEquals("one", scalar(c, "SELECT fingerprint FROM _sqlapp_transform_state"));
			run(c, List.of(m), e -> e.materializeIncremental(c, m, "SELECT 3 AS id,'three' AS label", false, "new"));
			assertEquals(1, number(c, "SELECT count(*) FROM \"Order\""));
			assertEquals("new", scalar(c, "SELECT fingerprint FROM _sqlapp_transform_state"));
		}
	}

	@Test
	void declaredValuesCannotBeSilentlyCoercedTruncatedOrGivenGeneratedKeys() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.TABLE);
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			for (String query : List.of("SELECT '01' AS id,'x' AS label", "SELECT NULL AS id,'x' AS label",
					"SELECT 2147483648 AS id,'x' AS label", "SELECT 1 AS id,'123456789' AS label",
					"SELECT 1 AS id, 'a'||char(0)||'1234567' AS label", "SELECT 1 AS id, 123 AS label",
					"SELECT 1 AS id, X'01' AS label", "SELECT 1 AS id, 'x' AS label, 3 AS extra"))
				assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materialize(c, m, query)),
						query);
			assertEquals("one", scalar(c, "SELECT label FROM \"Order\""));
			assertEquals(0, number(c, "SELECT count(*) FROM temp.sqlite_schema WHERE name LIKE '_sqlapp_stage_%'"));
		}
	}

	@Test
	void evaluatesQueriesOnceAndBindsParametersWithoutMetadataCoercion() throws Exception {
		try (var c = open()) {
			var calls = new AtomicInteger();
			Function.create(c, "tick", new Function() {
				@Override
				protected void xFunc() throws SQLException {
					result(calls.incrementAndGet());
				}
			});
			var m = new MigrationModel("bound", null,
					"SELECT tick() AS n, /*payload*/'x' AS value, /*bytes*/X'' AS bytes",
					MigrationModel.Materialization.TABLE,
					Map.of("payload", "000123  ", "bytes", new byte[] { 0, 1, 0 }));
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			assertEquals(1, calls.get());
			assertEquals("000123  ", scalar(c, "SELECT value FROM bound"));
			assertEquals("000100", scalar(c, "SELECT hex(bytes) FROM bound"));
		}
	}

	@Test
	void rejectsUnmanagedStateOutputsTriggersForeignKeysAndContractChanges() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.TABLE);
			sql(c, "CREATE TABLE \"Order\"(id INTEGER)");
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materialize(c, m, m.sql())));
			sql(c, "DROP TABLE \"Order\"");
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			sql(c, "CREATE TEMP TRIGGER unsafe AFTER INSERT ON main.\"Order\" BEGIN SELECT 1; END");
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materialize(c, m, m.sql())));
			sql(c, "DROP TRIGGER temp.unsafe");
			sql(c, "CREATE TABLE child(id INTEGER REFERENCES \"Order\"(id))");
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materialize(c, m, m.sql())));
			sql(c, "DROP TABLE child");
			sql(c, "ALTER TABLE \"Order\" ADD COLUMN extra TEXT");
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materialize(c, m, m.sql())));
		}
	}

	@Test
	void wholeRunRollbackRemovesDdlRowsAndOwnership() throws Exception {
		try (var c = open()) {
			var first = model(MigrationModel.Materialization.TABLE);
			var second = new MigrationModel("bad", "SELECT 1 AS id", MigrationModel.Materialization.TABLE);
			assertThrows(SQLException.class, () -> run(c, List.of(first, second), e -> {
				e.materialize(c, first, first.sql());
				e.materialize(c, second, "SELECT * FROM missing");
			}));
			assertEquals(0,
					number(c, "SELECT count(*) FROM sqlite_schema WHERE name IN ('Order','_sqlapp_transform_state')"));
		}
	}

	@Test
	void compositeAndKeysOnlyIncrementalModelsUseNativeConflictTargets() throws Exception {
		try (var c = open()) {
			var m = new MigrationModel("keys", null, "SELECT 1 AS a,'x' AS b",
					MigrationModel.Materialization.INCREMENTAL, Map.of(),
					List.of(new MigrationModelColumn("a", DataType.INT, null, null, true),
							new MigrationModelColumn("b", DataType.VARCHAR, 8L, null, true)),
					List.of("a", "b"));
			run(c, List.of(m), e -> e.materializeIncremental(c, m, m.sql(), false, "f"));
			run(c, List.of(m),
					e -> e.materializeIncremental(c, m, "SELECT 1 AS a,'x' AS b UNION ALL SELECT 1,'y'", true, "f"));
			assertEquals(2, number(c, "SELECT count(*) FROM keys"));
		}
	}

	@Test
	void validatesBooleansBlobSizesAndExactRealConversions() throws Exception {
		try (var c = open()) {
			var m = new MigrationModel("scalars", null, "SELECT 1 AS flag, X'000100' AS bytes, 1.25 AS number",
					MigrationModel.Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("flag", DataType.BOOLEAN, null, null, false),
							new MigrationModelColumn("bytes", DataType.VARBINARY, 3L, null, false),
							new MigrationModelColumn("number", DataType.DOUBLE, null, null, false)),
					List.of());
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			assertEquals("000100", scalar(c, "SELECT hex(bytes) FROM scalars"));
			for (String query : List.of("SELECT 2 AS flag, X'00' AS bytes, 1.0 AS number",
					"SELECT 1 AS flag, X'00010000' AS bytes, 1.0 AS number",
					"SELECT 1 AS flag, X'00' AS bytes, 9007199254740993 AS number"))
				assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materialize(c, m, query)));
			run(c, List.of(m), e -> e.materialize(c, m, "SELECT NULL AS flag, NULL AS bytes, NULL AS number"));
			assertNull(scalar(c, "SELECT bytes FROM scalars"));
		}
	}

	@Test
	void rejectsUnsupportedTypesSchemasSettingsAndUnmanagedStateBeforeOutput() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			var decimal = new MigrationModel("unsupported", null, "SELECT 1 AS n", MigrationModel.Materialization.TABLE,
					Map.of(), List.of(new MigrationModelColumn("n", DataType.DECIMAL, 8L, 2, false)), List.of());
			assertThrows(IllegalArgumentException.class, () -> e.validateModels(c, List.of(decimal)));
			var integerWidth = new MigrationModel("unsupported", null, "SELECT 1 AS n",
					MigrationModel.Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("n", DataType.INT, 2L, null, false)), List.of());
			assertThrows(IllegalArgumentException.class, () -> e.validateModels(c, List.of(integerWidth)));
			var otherSchema = new MigrationModel("other", "attached", "SELECT 1 AS n",
					MigrationModel.Materialization.TABLE, Map.of());
			assertThrows(IllegalArgumentException.class, () -> e.validateModels(c, List.of(otherSchema)));
			var m = model(MigrationModel.Materialization.TABLE);
			sql(c, "PRAGMA query_only=ON");
			assertThrows(IllegalArgumentException.class, () -> e.validateModels(c, List.of(m)));
			sql(c, "PRAGMA query_only=OFF");
			sql(c, "PRAGMA ignore_check_constraints=ON");
			assertThrows(IllegalArgumentException.class, () -> e.validateModels(c, List.of(m)));
			sql(c, "PRAGMA ignore_check_constraints=OFF");
			c.setAutoCommit(false);
			assertThrows(IllegalArgumentException.class, () -> e.beginRun(c, List.of(m),
					new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.TRUNCATE, null)));
			assertThrows(IllegalArgumentException.class,
					() -> e.beginRun(c, List.of(m), new MigrationModelExecutionSettings(
							MigrationModelExecutionSettings.Replacement.AUTO, java.time.Duration.ofSeconds(1))));
			c.rollback();
			c.setAutoCommit(true);
			sql(c, "CREATE TABLE _sqlapp_transform_state(n INTEGER)");
			assertThrows(IllegalArgumentException.class, () -> e.validateModels(c, List.of(m)));
			assertEquals(0, number(c, "SELECT count(*) FROM sqlite_schema WHERE name='Order'"));
		}
	}

	@Test
	void rejectsDuplicateLabelsMultipleStatementsAndSchemaChanges() throws Exception {
		try (var c = open()) {
			var m = new MigrationModel("output", "SELECT 1 AS id", MigrationModel.Materialization.TABLE);
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(m), e -> e.materialize(c, m, "SELECT 1 AS id, 2 AS ID")));
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(m), e -> e.materialize(c, m, "SELECT 1 AS id; SELECT 2 AS ignored")));
			run(c, List.of(m),
					e -> e.materialize(c, m, "/* leading */ WITH input AS (SELECT 1 AS id) SELECT id FROM input;"));
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(m), e -> e.materialize(c, m, "SELECT 1 AS id, 2 AS extra")));
			assertEquals(1, number(c, "SELECT id FROM output"));
		}
	}

	@Test
	void dropRecreateAndRenameCannotInheritOwnership() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.TABLE);
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			sql(c, "ALTER TABLE \"Order\" RENAME TO renamed");
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materialize(c, m, m.sql())));
			var renamed = new MigrationModel("renamed", m.sql(), MigrationModel.Materialization.TABLE);
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(renamed), e -> e.materialize(c, renamed, renamed.sql())));
			sql(c, "CREATE TABLE \"Order\"(id INTEGER,label TEXT)");
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(m), e -> e.materialize(c, m, m.sql())));
		}
	}

	@Test
	void safeDefaultDeleteKeepsUniquenessConstraintsEnforced() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.TABLE);
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			sql(c, "CREATE UNIQUE INDEX unique_label ON \"Order\"(label)");
			assertThrows(SQLException.class, () -> run(c, List.of(m),
					e -> e.materialize(c, m, "SELECT 2 AS id,'same' AS label UNION ALL SELECT 3,'same'")));
			assertEquals("one", scalar(c, "SELECT label FROM \"Order\""));
		}
	}

	@Test
	void writerLockIsAcquiredBeforeAnyModelQuery(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		String url = "jdbc:sqlite:" + directory.resolve("lock.db");
		try (var first = DriverManager.getConnection(url); var second = DriverManager.getConnection(url)) {
			var m = model(MigrationModel.Materialization.TABLE);
			sql(second, "PRAGMA busy_timeout=10");
			first.setAutoCommit(false);
			var e1 = MigrationModelExecutorResolver.resolve(first);
			e1.beginRun(first, List.of(m), MigrationModelExecutionSettings.DEFAULT);
			second.setAutoCommit(false);
			var e2 = MigrationModelExecutorResolver.resolve(second);
			assertThrows(SQLException.class,
					() -> e2.beginRun(second, List.of(m), MigrationModelExecutionSettings.DEFAULT));
			second.rollback();
			second.setAutoCommit(true);
			first.rollback();
			first.setAutoCommit(true);
			run(second, List.of(m), e -> e.materialize(second, m, m.sql()));
		}
	}

	@Test
	void longParametersAndUnicodeArePreservedWithoutNarrowMetadata() throws Exception {
		try (var c = open()) {
			String value = "abc ".repeat(12_000);
			var m = new MigrationModel("long_value", null, "SELECT /*text*/'x' AS text",
					MigrationModel.Materialization.TABLE, Map.of("text", value));
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			assertEquals(value, scalar(c, "SELECT text FROM long_value"));
			var unicode = new MigrationModel("unicode", null, "SELECT '日本語' AS text",
					MigrationModel.Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("text", DataType.VARCHAR, 3L, null, false)), List.of());
			run(c, List.of(unicode), e -> e.materialize(c, unicode, unicode.sql()));
			assertEquals("日本語", scalar(c, "SELECT text FROM unicode"));
		}
	}

	@Test
	void consumesAndClosesStreamOnlyAfterActualEvaluation() throws Exception {
		try (var c = open()) {
			var payload = new java.io.ByteArrayInputStream(new byte[] { 0, 1, 2, 0 }) {
				boolean closed;

				@Override
				public synchronized int read(byte[] bytes, int offset, int length) {
					if (closed)
						throw new IllegalStateException("stream closed before binding");
					return super.read(bytes, offset, length);
				}

				@Override
				public void close() {
					closed = true;
				}
			};
			var m = new MigrationModel("streamed", null, "SELECT /*payload*/X'' AS bytes",
					MigrationModel.Materialization.TABLE, Map.of("payload", payload));
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			assertEquals("00010200", scalar(c, "SELECT hex(bytes) FROM streamed"));
			assertTrue(payload.closed);
		}
	}

	@Test
	void featureMinimumDoesNotChangeOlderDialectResolution() throws Exception {
		try (var c = open()) {
			assertInstanceOf(com.sqlapp.data.db.dialect.sqlite.Sqlite.class,
					com.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect("SQLite", 3, 36, null));
			var executor = MigrationModelExecutorResolver.resolve(c);
			Function.create(c, "sqlite_version", new Function() {
				@Override
				protected void xFunc() throws SQLException {
					result("3.36.0");
				}
			});
			assertThrows(IllegalArgumentException.class,
					() -> executor.validateModels(c, List.of(model(MigrationModel.Materialization.TABLE))));
			assertEquals(0, number(c, "SELECT count(*) FROM sqlite_schema"));
		}
	}

	@Test
	void viewCompilationDoesNotEvaluateExpressions() throws Exception {
		try (var c = open()) {
			var calls = new AtomicInteger();
			Function.create(c, "tick", new Function() {
				@Override
				protected void xFunc() throws SQLException {
					result(calls.incrementAndGet());
				}
			});
			var m = new MigrationModel("lazy", "SELECT tick() AS n", MigrationModel.Materialization.VIEW);
			run(c, List.of(m), e -> e.materialize(c, m, m.sql()));
			assertEquals(0, calls.get());
			assertEquals(1, number(c, "SELECT n FROM lazy"));
		}
	}

	@Test
	void catalogPreflightUsesConstantQueryCountForManyOutputs() throws Exception {
		try (var c = open()) {
			var executor = MigrationModelExecutorResolver.resolve(c);
			var count = new AtomicInteger();
			var traced = (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
					new Class<?>[] { Connection.class }, (proxy, method, args) -> {
						try {
							Object result = method.invoke(c, args);
							if (!method.getName().equals("createStatement"))
								return result;
							var statement = (java.sql.Statement) result;
							return java.lang.reflect.Proxy.newProxyInstance(java.sql.Statement.class.getClassLoader(),
									new Class<?>[] { java.sql.Statement.class }, (p, called, arguments) -> {
										if (called.getName().equals("executeQuery"))
											count.incrementAndGet();
										try {
											return called.invoke(statement, arguments);
										} catch (java.lang.reflect.InvocationTargetException failure) {
											throw failure.getCause();
										}
									});
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			executor.validateModels(traced, List.of(model(MigrationModel.Materialization.TABLE)));
			int one = count.getAndSet(0);
			var many = java.util.stream.IntStream.range(0, 20)
					.mapToObj(i -> new MigrationModel("m" + i, "SELECT 1 AS id", MigrationModel.Materialization.TABLE))
					.toList();
			executor.validateModels(traced, many);
			assertEquals(one, count.get());
			assertTrue(one > 0);
		}
	}

	@Test
	void emptySelectionDoesNotCreateOwnershipState() throws Exception {
		try (var c = open()) {
			run(c, List.of(), e -> {
			});
			assertEquals(0, number(c, "SELECT count(*) FROM sqlite_schema"));
		}
	}

	@Test
	void fullRefreshCanAdoptAnEquivalentManagedTableForIncrementalUse() throws Exception {
		try (var c = open()) {
			var table = model(MigrationModel.Materialization.TABLE);
			var incremental = model(MigrationModel.Materialization.INCREMENTAL);
			run(c, List.of(table), e -> e.materialize(c, table, table.sql()));
			run(c, List.of(incremental), e -> {
				assertTrue(e.incrementalState(c, incremental).exists());
				assertNull(e.incrementalState(c, incremental).fingerprint());
				e.materializeIncremental(c, incremental, incremental.sql(), false, "new");
			});
			assertEquals("new", scalar(c, "SELECT fingerprint FROM _sqlapp_transform_state"));
		}
	}
}
