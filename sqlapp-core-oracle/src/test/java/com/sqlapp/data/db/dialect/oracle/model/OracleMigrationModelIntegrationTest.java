/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.model;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.*;
import java.util.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.*;
import com.sqlapp.jdbc.bulk.*;

/** Opt-in Oracle; unique model names in an explicitly authorized test owner. */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_ORACLE_MODELS_URL", matches = ".+")
class OracleMigrationModelIntegrationTest {
	private final String name =
			"Order_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

	private String target() {
		return "\"" + name + "\"";
	}

	private Connection open() throws SQLException {
		return DriverManager.getConnection(
				System.getenv("SQLAPP_TEST_ORACLE_MODELS_URL"),
				System.getenv("SQLAPP_TEST_ORACLE_MODELS_USER"),
				System.getenv("SQLAPP_TEST_ORACLE_MODELS_PASSWORD"));
	}

	private void sql(Connection c, String sql) throws SQLException {
		try (var s = c.createStatement()) {
			s.execute(sql);
		}
	}

	private Object scalar(Connection c, String sql) throws SQLException {
		try (var s = c.createStatement();
				var r = s.executeQuery(sql)) {
			assertTrue(r.next());
			return r.getObject(1);
		}
	}

	private long number(Connection c, String sql) throws SQLException {
		return ((Number) scalar(c, sql)).longValue();
	}

	private MigrationModel model(MigrationModel.Materialization kind) {
		return new MigrationModel(
				name,
				null,
				"SELECT 1 AS id,CAST(N'one' AS NVARCHAR2(8)) AS label FROM DUAL",
				kind,
				Map.of(),
				kind == MigrationModel.Materialization.VIEW
						? List.of()
						: List.of(
								new MigrationModelColumn("id", DataType.INT, null, null, true),
								new MigrationModelColumn(
										"label", DataType.NVARCHAR, 8L, null, false)),
				kind == MigrationModel.Materialization.VIEW ? List.of() : List.of("id"));
	}

	private MigrationModelExecutor executor(Connection c, MigrationModel m) throws SQLException {
		var e = MigrationModelExecutorResolver.resolve(c);
		e.reviewModels(c, List.of(m), MigrationModelExecutionSettings.DEFAULT);
		e.beginRun(c, List.of(m), MigrationModelExecutionSettings.DEFAULT);
		return e;
	}

	@Test
	void tableRefreshPreservesIdentityIndexesAndDependentViews() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.TABLE);
			var e = executor(c, m);
			e.materialize(c, m, m.sql());
			long id =
					number(
							c,
							"SELECT object_id FROM user_objects WHERE object_type='TABLE' AND object_name='"
									+ name
									+ "'");
			sql(c, "CREATE INDEX \"IX_" + name + "\" ON " + target() + "(\"label\")");
			sql(c, "CREATE VIEW \"V_" + name + "\" AS SELECT * FROM " + target());
			e.materialize(c, m, "SELECT 2 AS id,N'漢字' AS label FROM DUAL");
			assertEquals(
					id,
					number(
							c,
							"SELECT object_id FROM user_objects WHERE object_type='TABLE' AND object_name='"
									+ name
									+ "'"));
			assertEquals("漢字", scalar(c, "SELECT \"label\" FROM \"V_" + name + "\""));
			assertTrue(c.getAutoCommit());
		}
	}

	@Test
	void incrementalMergesRowsAndRollsBackInvalidRowsWithLineage() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.INCREMENTAL);
			var e = executor(c, m);
			e.materializeIncremental(c, m, m.sql(), false, "one");
			e.materializeIncremental(
					c,
					m,
					"SELECT 1 AS id,N'changed' AS label FROM DUAL UNION ALL SELECT 2,N'two' FROM DUAL",
					true,
					"one");
			assertEquals(2, number(c, "SELECT count(*) FROM " + target()));
			assertEquals(
					"changed", scalar(c, "SELECT \"label\" FROM " + target() + " WHERE \"id\"=1"));
			for (String query :
					List.of(
							"SELECT 3 AS id,N'123456789' AS label FROM DUAL",
							"SELECT NULL AS id,N'bad' AS label FROM DUAL",
							"SELECT 3 AS id,N'a' AS label FROM DUAL UNION ALL SELECT 3,N'b' FROM DUAL"))
				assertThrows(
						Exception.class, () -> e.materializeIncremental(c, m, query, false, "new"));
			assertEquals("one", e.incrementalState(c, m).fingerprint());
			assertEquals(2, number(c, "SELECT count(*) FROM " + target()));
			assertThrows(
					IllegalArgumentException.class,
					() -> e.materializeIncremental(c, m, m.sql(), true, "changed"));
		}
	}

	@Test
	void viewReplacementKeepsDependentsAndRejectsInvalidSql() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.VIEW);
			var e = executor(c, m);
			e.materialize(c, m, m.sql());
			sql(c, "CREATE VIEW \"V_" + name + "\" AS SELECT id FROM " + target());
			e.materialize(c, m, "WITH x AS(SELECT 3 AS id FROM DUAL) SELECT id FROM x");
			assertEquals(3, number(c, "SELECT id FROM \"V_" + name + "\""));
			assertThrows(
					SQLException.class,
					() -> e.materialize(c, m, "SELECT * FROM missing_oracle_source"));
			assertEquals(3, number(c, "SELECT id FROM \"V_" + name + "\""));
		}
	}

	@Test
	void cteParametersAndSequenceAreEvaluatedOnlyOnce() throws Exception {
		try (var c = open()) {
			String seq = "SEQ_" + name;
			sql(c, "CREATE SEQUENCE \"" + seq + "\" START WITH 1");
			var m =
					new MigrationModel(
							name,
							null,
							"WITH x AS(SELECT /*v*/1 AS n FROM DUAL) SELECT \""
									+ seq
									+ "\".NEXTVAL AS id,n FROM x",
							MigrationModel.Materialization.TABLE,
							Map.of("v", 9));
			var e = executor(c, m);
			e.materialize(c, m, m.sql());
			assertEquals(1, number(c, "SELECT id FROM " + target()));
			assertEquals(9, number(c, "SELECT n FROM " + target()));
			assertEquals(2, number(c, "SELECT \"" + seq + "\".NEXTVAL FROM DUAL"));
		}
	}

	@Test
	void unmanagedOutputsUnsupportedSettingsAndSchemaChangesRefuse() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.TABLE);
			sql(c, "CREATE TABLE " + target() + "(id NUMBER)");
			assertThrows(IllegalArgumentException.class, () -> executor(c, m));
			sql(c, "DROP TABLE " + target());
			var e = executor(c, m);
			e.materialize(c, m, m.sql());
			var changed =
					new MigrationModel(
							name,
							null,
							m.sql(),
							MigrationModel.Materialization.TABLE,
							Map.of(),
							List.of(
									new MigrationModelColumn("id", DataType.INT, null, null, true),
									new MigrationModelColumn(
											"label", DataType.NVARCHAR, 16L, null, false)),
							List.of("id"));
			assertThrows(
					IllegalArgumentException.class, () -> e.materialize(c, changed, changed.sql()));
			assertThrows(
					IllegalArgumentException.class,
					() ->
							e.reviewModels(
									c,
									List.of(m),
									new MigrationModelExecutionSettings(
											MigrationModelExecutionSettings.Replacement.AUTO,
											null,
											true)));
			assertThrows(
					IllegalArgumentException.class,
					() ->
							e.reviewModels(
									c,
									List.of(m),
									new MigrationModelExecutionSettings(
											MigrationModelExecutionSettings.Replacement.TRUNCATE,
											null)));
		}
	}

	@Test
	void publicationConstraintFailureRollsBackRowsAndLineage() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.INCREMENTAL);
			var e = executor(c, m);
			e.materializeIncremental(c, m, m.sql(), false, "one");
			sql(c, "ALTER TABLE " + target() + " ADD CHECK (\"id\"<5)");
			assertThrows(
					SQLException.class,
					() ->
							e.materializeIncremental(
									c,
									m,
									"SELECT 10 AS id,N'bad' AS label FROM DUAL",
									false,
									"new"));
			assertEquals(1, number(c, "SELECT \"id\" FROM " + target()));
			assertEquals("one", e.incrementalState(c, m).fingerprint());
			assertTrue(c.getAutoCommit());
		}
	}

	@Test
	void binaryTemporalAndHighPrecisionValuesArePreserved() throws Exception {
		try (var c = open()) {
			var decimal = new java.math.BigDecimal("0.12345678901234567890123456789012345678");
			var m =
					new MigrationModel(
							name,
							null,
							"SELECT /*n*/1 AS n,/*b*/NULL AS b,TO_TIMESTAMP_TZ('2024-01-02 03:04:05.123456789 +08:00','YYYY-MM-DD HH24:MI:SS.FF9 TZH:TZM') AS ts FROM DUAL",
							MigrationModel.Materialization.TABLE,
							Map.of("n", decimal, "b", new byte[] {1, 0, 2, 0}));
			var e = executor(c, m);
			e.materialize(c, m, m.sql());
			assertEquals(
					0,
					decimal.compareTo(
							(java.math.BigDecimal) scalar(c, "SELECT n FROM " + target())));
			assertEquals("01000200", scalar(c, "SELECT RAWTOHEX(b) FROM " + target()));
			assertEquals(
					"2024-01-02 03:04:05.123456789 +08:00",
					scalar(
							c,
							"SELECT TO_CHAR(ts,'YYYY-MM-DD HH24:MI:SS.FF9 TZH:TZM') FROM "
									+ target()));
		}
	}

	@Test
	void keysOnlyIncrementalAndInvalidParameters() throws Exception {
		try (var c = open()) {
			var key =
					new MigrationModel(
							name,
							null,
							"SELECT 1 AS id FROM DUAL",
							MigrationModel.Materialization.INCREMENTAL,
							Map.of(),
							List.of(new MigrationModelColumn("id", DataType.INT, null, null, true)),
							List.of("ID"));
			var e = executor(c, key);
			e.materializeIncremental(c, key, key.sql(), false, "keys");
			e.materializeIncremental(
					c, key, "SELECT 1 AS id FROM DUAL UNION ALL SELECT 2 FROM DUAL", true, "keys");
			assertEquals(2, number(c, "SELECT count(*) FROM " + target()));
			sql(c, "DROP TABLE " + target());
			for (Object value :
					List.of(
							new java.math.BigDecimal("123456789012345678901234567890123456789"),
							new java.math.BigDecimal("1e-131"),
							String.valueOf((char) 0xd800))) {
				var m =
						new MigrationModel(
								name,
								null,
								"SELECT /*v*/1 AS n FROM DUAL",
								MigrationModel.Materialization.TABLE,
								Map.of("v", value));
				assertThrows(
						IllegalArgumentException.class,
						() -> executor(c, m).materialize(c, m, m.sql()));
			}
		}
	}

	@Test
	void lostCommitResponseKeepsStagesAndReportsUncertainty() throws Exception {
		Set<String> before;
		Set<String> retained;
		try (var c = open()) {
			before = stages(c);
			var proxy =
					(Connection)
							java.lang.reflect.Proxy.newProxyInstance(
									getClass().getClassLoader(),
									new Class<?>[] {Connection.class},
									(p, method, args) -> {
										try {
											Object result = method.invoke(c, args);
											if (method.getName().equals("commit"))
												throw new SQLException(
														"simulated row secret", "08006");
											return result;
										} catch (
												java.lang.reflect.InvocationTargetException
														failure) {
											throw failure.getCause();
										}
									});
			var m = model(MigrationModel.Materialization.INCREMENTAL);
			var e = executor(proxy, m);
			var failure =
					assertThrows(
							OracleModelPublicationException.class,
							() -> e.materializeIncremental(proxy, m, m.sql(), false, "one"));
			assertEquals(
					MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
			assertFalse(failure.getMessage().contains("secret"));
			retained = stages(c);
			retained.removeAll(before);
			assertEquals(2, retained.size());
			assertEquals(1, number(c, "SELECT \"id\" FROM " + target()));
		}
		try (var c = open()) {
			for (String stage : retained) sql(c, "DROP TABLE \"" + stage + "\"");
		}
	}

	@Test
	void unconfirmedRollbackDoesNotRunDdlCleanup() throws Exception {
		Set<String> retained;
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.INCREMENTAL);
			var e = executor(c, m);
			e.materializeIncremental(c, m, m.sql(), false, "one");
			sql(c, "ALTER TABLE " + target() + " ADD CHECK(\"id\"<5)");
			var before = stages(c);
			var proxy =
					(Connection)
							java.lang.reflect.Proxy.newProxyInstance(
									getClass().getClassLoader(),
									new Class<?>[] {Connection.class},
									(p, method, args) -> {
										if (method.getName().equals("rollback"))
											throw new SQLException(
													"simulated rollback response failure", "08006");
										try {
											return method.invoke(c, args);
										} catch (
												java.lang.reflect.InvocationTargetException
														failure) {
											throw failure.getCause();
										}
									});
			var failure =
					assertThrows(
							OracleModelPublicationException.class,
							() ->
									executor(proxy, m)
											.materializeIncremental(
													proxy,
													m,
													"SELECT 10 AS id,N'bad' AS label FROM DUAL",
													false,
													"new"));
			assertEquals(
					MigrationModelPublicationException.Outcome.ROLLBACK_UNCONFIRMED,
					failure.outcome());
			assertFalse(c.getAutoCommit());
			// The proxy never sent rollback; this test owns the actual connection.
			c.rollback();
			c.setAutoCommit(true);
			retained = stages(c);
			retained.removeAll(before);
			assertEquals(2, retained.size());
			assertEquals(1, number(c, "SELECT \"id\" FROM " + target()));
			assertEquals("one", e.incrementalState(c, m).fingerprint());
		}
		try (var c = open()) {
			for (String stage : retained) sql(c, "DROP TABLE \"" + stage + "\"");
		}
	}

	private Set<String> stages(Connection c) throws SQLException {
		var names = new HashSet<String>();
		try (var s = c.createStatement();
				var r =
						s.executeQuery(
								"SELECT table_name FROM user_tables WHERE table_name LIKE 'SQLAPP_TMP_%'")) {
			while (r.next()) names.add(r.getString(1));
		}
		return names;
	}
}
