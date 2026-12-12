/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.hsql.model;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.*;
import com.sqlapp.jdbc.bulk.*;

class HsqlMigrationModelExecutorTest {
	private Connection open() throws SQLException {
		return DriverManager.getConnection("jdbc:hsqldb:mem:transform_" + UUID.randomUUID() + ";shutdown=true", "SA",
				"");
	}

	private MigrationModel model(MigrationModel.Materialization kind) {
		return new MigrationModel("Order", null, "SELECT 1 AS id,'one' AS label FROM (VALUES(0))", kind, Map.of(),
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

	@Test
	void resolvesAndBuildsThenRefreshesTablesWithDependentViewsAndIndexes() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			assertInstanceOf(HsqlMigrationModelExecutor.class, e);
			assertFalse(e.supportsTransactions());
			var m = model(MigrationModel.Materialization.TABLE);
			e.materialize(c, m, m.sql());
			sql(c, "CREATE VIEW totals AS SELECT * FROM \"Order\"");
			sql(c, "CREATE INDEX extra ON \"Order\"(\"label\")");
			sql(c, "ALTER TABLE \"Order\" ADD CHECK(\"id\">0)");
			Object marker = scalar(c, "SELECT REMARKS FROM INFORMATION_SCHEMA.SYSTEM_TABLES WHERE TABLE_NAME='Order'");
			e.materialize(c, m, "SELECT 2 AS id,'two' AS label FROM (VALUES(0))");
			assertEquals(2, number(c, "SELECT \"id\" FROM totals"));
			assertEquals(marker,
					scalar(c, "SELECT REMARKS FROM INFORMATION_SCHEMA.SYSTEM_TABLES WHERE TABLE_NAME='Order'"));
			assertEquals(1,
					number(c, "SELECT count(*) FROM INFORMATION_SCHEMA.SYSTEM_INDEXINFO WHERE INDEX_NAME='EXTRA'"));
			assertThrows(SQLException.class,
					() -> e.materialize(c, m, "SELECT -1 AS id,'bad' AS label FROM (VALUES(0))"));
			assertEquals(2, number(c, "SELECT \"id\" FROM totals"));
		}
	}

	@Test
	void createsAndAltersViewsWithoutDroppingDependents() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			var m = model(MigrationModel.Materialization.VIEW);
			e.materialize(c, m, m.sql());
			sql(c, "CREATE VIEW dependent AS SELECT * FROM \"Order\"");
			e.materialize(c, m, "SELECT 2 AS id,'two' AS label FROM (VALUES(0))");
			assertEquals(2, number(c, "SELECT id FROM dependent"));
			assertThrows(Exception.class, () -> e.materialize(c, m, "SELECT missing FROM no_such_table"));
			assertEquals(2, number(c, "SELECT id FROM dependent"));
		}
	}

	@Test
	void mergesIncrementalAndKeepsLineageOnRejectedValues() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			var m = model(MigrationModel.Materialization.INCREMENTAL);
			e.materializeIncremental(c, m, m.sql(), false, "lineage");
			e.materializeIncremental(c, m, "SELECT * FROM (VALUES(1,'updated'),(2,'two')) AS x(id,label)", true,
					"lineage");
			assertEquals(2, number(c, "SELECT count(*) FROM \"Order\""));
			for (var bad : List.of("SELECT 3 AS id,'too long for the column' AS label FROM (VALUES(0))",
					"SELECT * FROM (VALUES(3,'a'),(3,'b')) AS x(id,label)",
					"SELECT NULL AS id,'x' AS label FROM (VALUES(0))")) {
				assertThrows(Exception.class, () -> e.materializeIncremental(c, m, bad, true, "lineage"));
				assertEquals(2, number(c, "SELECT count(*) FROM \"Order\""));
				assertEquals("lineage", e.incrementalState(c, m).fingerprint());
			}
			assertThrows(IllegalArgumentException.class,
					() -> e.materializeIncremental(c, m, m.sql(), true, "changed"));
			e.materializeIncremental(c, m, m.sql(), false, "changed");
			assertEquals("changed", e.incrementalState(c, m).fingerprint());
			assertEquals(1, number(c, "SELECT count(*) FROM \"Order\""));
		}
	}

	@Test
	void bindsParametersAndSupportsEmptyFixturesAndNullableValues() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			var m = new MigrationModel("Order", null,
					"SELECT CAST(/*value*/1 AS INTEGER) AS id, CAST(NULL AS VARCHAR(8)) AS label FROM (VALUES(0))",
					MigrationModel.Materialization.TABLE, Map.of("value", 7),
					model(MigrationModel.Materialization.TABLE).columns(), List.of("id"));
			e.materialize(c, m, m.sql());
			e.materialize(c, m, m.sql().replace("CAST(NULL AS VARCHAR(8))", "NULL"));
			assertEquals(7, number(c, "SELECT \"id\" FROM \"Order\""));
			var empty = MigrationModelUnitTest.Fixture.rows(List.of("id"), List.of());
			assertEquals(0, number(c, "SELECT count(*) FROM " + e.fixtureRelation(empty) + " x"));
		}
	}

	@Test
	void rejectsUnmanagedOutputsAndUnsafeTargetsWithoutChangingRows() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			var m = model(MigrationModel.Materialization.TABLE);
			sql(c, "CREATE TABLE \"Order\"(id INTEGER)");
			sql(c, "INSERT INTO \"Order\" VALUES(9)");
			assertThrows(IllegalArgumentException.class, () -> e.materialize(c, m, m.sql()));
			assertEquals(9, number(c, "SELECT id FROM \"Order\""));
			sql(c, "DROP TABLE \"Order\"");
			e.materialize(c, m, m.sql());
			sql(c, "CREATE TABLE child(id INTEGER REFERENCES \"Order\"(\"id\"))");
			assertThrows(IllegalArgumentException.class, () -> e.materialize(c, m, m.sql()));
		}
	}

	@Test
	void rejectsUnsafeSettingsAndCallerTransactions() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			var m = model(MigrationModel.Materialization.TABLE);
			e.beginRun(c, List.of(m), MigrationModelExecutionSettings.DEFAULT);
			e.beginRun(c, List.of(m),
					new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.DELETE, null));
			assertThrows(IllegalArgumentException.class, () -> e.beginRun(c, List.of(m),
					new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.TRUNCATE, null)));
			c.setAutoCommit(false);
			assertThrows(IllegalArgumentException.class, () -> e.materialize(c, m, m.sql()));
			c.rollback();
			c.setAutoCommit(true);
			sql(c, "SET DATABASE SQL IGNORECASE TRUE");
			assertThrows(IllegalArgumentException.class, () -> e.materialize(c, m, m.sql()));
		}
	}

	private Connection traced(Connection nativeConnection, List<String> calls, boolean commitLost,
			boolean rollbackLost) {
		return (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (p, m, a) -> {
					calls.add(m.getName().equals("prepareStatement") ? (String) a[0] : m.getName());
					if (m.getName().equals("commit") && commitLost) {
						nativeConnection.commit();
						throw new SQLException("Lost acknowledgement", "08006");
					}
					if (m.getName().equals("rollback") && rollbackLost)
						throw new SQLException("Rollback unavailable", "08006");
					try {
						return m.invoke(nativeConnection, a);
					} catch (java.lang.reflect.InvocationTargetException failure) {
						throw failure.getCause();
					}
				});
	}

	@Test
	void rejectsLossyNumericTemporalAndBinaryValues() throws Exception {
		record Example(DataType type, Long length, Integer scale, String good, String bad) {
		}
		for (var example : List.of(new Example(DataType.DECIMAL, 5L, 2, "1.25", "1.255"),
				new Example(DataType.NUMERIC, 5L, 2, "1.25", "1.255"),
				new Example(DataType.VARCHAR, 2L, null, "'a'", "'a   '"),
				new Example(DataType.TIMESTAMP_WITH_TIMEZONE, 3L, null, "TIMESTAMP '2026-01-01 00:00:00.123+09:00'",
						"TIMESTAMP '2026-01-01 00:00:00.123456+09:00'"),
				new Example(DataType.TIMESTAMP, 3L, null, "TIMESTAMP '2026-01-01 00:00:00.123'",
						"TIMESTAMP '2026-01-01 00:00:00.123456'"),
				new Example(DataType.VARBINARY, 2L, null, "X'0001'", "X'000100'"),
				new Example(DataType.BINARY, 2L, null, "X'0102'", "X'010200'"))) {
			try (var c = open()) {
				var e = MigrationModelExecutorResolver.resolve(c);
				var m = new MigrationModel("typed", null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
						List.of(new MigrationModelColumn("v", example.type(), example.length(), example.scale(),
								false)),
						List.of());
				e.materialize(c, m, "SELECT " + example.good() + " AS v FROM (VALUES(0))");
				assertThrows(Exception.class,
						() -> e.materialize(c, m, "SELECT " + example.bad() + " AS v FROM (VALUES(0))"),
						example.type().toString());
				assertEquals(1, number(c, "SELECT count(*) FROM \"typed\""));
			}
		}
	}

	@Test
	void supportsCompositeAndKeyOnlyIncrementalModels() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			var columns = List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
					new MigrationModelColumn("part", DataType.INT, null, null, true),
					new MigrationModelColumn("label", DataType.VARCHAR, 8L, null, false));
			var m = new MigrationModel("fact", null, "SELECT 1", MigrationModel.Materialization.INCREMENTAL, Map.of(),
					columns, List.of("id", "part"));
			e.materializeIncremental(c, m, "SELECT * FROM (VALUES(1,1,'one'),(1,2,'two')) x(id,part,label)", false,
					"lineage");
			e.materializeIncremental(c, m, "SELECT * FROM (VALUES(1,1,'changed'),(2,1,'new')) x(id,part,label)", true,
					"lineage");
			assertEquals(3, number(c, "SELECT count(*) FROM \"fact\""));
			assertEquals("changed", scalar(c, "SELECT \"label\" FROM \"fact\" WHERE \"id\"=1 AND \"part\"=1"));
			var keys = new MigrationModel("keys", null, "SELECT 1", MigrationModel.Materialization.INCREMENTAL,
					Map.of(), List.of(columns.getFirst()), List.of("id"));
			e.materializeIncremental(c, keys, "SELECT 1 AS id FROM (VALUES(0))", false, "keys");
			e.materializeIncremental(c, keys, "SELECT * FROM (VALUES(1),(2)) x(id)", true, "keys");
			assertEquals(2, number(c, "SELECT count(*) FROM \"keys\""));
		}
	}

	@Test
	void rejectsChangedStructureKindsAndUnmanagedLineageStores() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			var m = model(MigrationModel.Materialization.TABLE);
			e.materialize(c, m, m.sql());
			assertThrows(IllegalArgumentException.class,
					() -> e.materialize(c, model(MigrationModel.Materialization.VIEW), m.sql()));
			sql(c, "ALTER TABLE \"Order\" ALTER COLUMN \"label\" SET DATA TYPE VARCHAR(10)");
			assertThrows(IllegalArgumentException.class, () -> e.materialize(c, m, m.sql()));
			assertEquals(1, number(c, "SELECT count(*) FROM \"Order\""));
			sql(c, "CREATE TABLE \"_sqlapp_transform_state\"(id INTEGER)");
			var incremental = new MigrationModel("fact", null, m.sql(), MigrationModel.Materialization.INCREMENTAL,
					Map.of(), m.columns(), m.primaryKey());
			assertThrows(IllegalArgumentException.class,
					() -> e.materializeIncremental(c, incremental, incremental.sql(), false, "lineage"));
		}
	}

	@Test
	void evaluatesQueryOnceAndDropsEveryPrivateStageAfterSuccessAndFailure() throws Exception {
		try (var c = open()) {
			sql(c, "CREATE SEQUENCE counter START WITH 42");
			var calls = new ArrayList<String>();
			var wrapped = traced(c, calls, false, false);
			var e = MigrationModelExecutorResolver.resolve(wrapped);
			var m = model(MigrationModel.Materialization.TABLE);
			e.materialize(wrapped, m, "SELECT NEXT VALUE FOR counter AS id,'one' AS label FROM (VALUES(0))");
			assertEquals(42, number(c, "SELECT \"id\" FROM \"Order\""));
			assertEquals(43, number(c, "VALUES(NEXT VALUE FOR counter)"));
			sql(c, "CREATE TABLE raw_invalid(value VARCHAR(8))");
			sql(c, "INSERT INTO raw_invalid VALUES('invalid')");
			assertThrows(SQLException.class, () -> e.materialize(wrapped, m,
					"SELECT CAST(value AS INTEGER) AS id,'bad' AS label FROM raw_invalid"));
			long stages = 0;
			for (String call : calls)
				if (call.startsWith("DECLARE LOCAL TEMPORARY TABLE ")) {
					String relation = call.substring("DECLARE LOCAL TEMPORARY TABLE ".length()).split("\\(", 2)[0]
							.strip();
					assertThrows(SQLException.class, () -> scalar(c, "SELECT count(*) FROM " + relation));
					stages++;
				}
			assertTrue(stages >= 3);
			assertEquals(42, number(c, "SELECT \"id\" FROM \"Order\""));
		}
	}

	@Test
	void lostCommitAcknowledgementReportsUncertaintyAndKeepsRowsAndLineageTogether() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.INCREMENTAL);
			var original = MigrationModelExecutorResolver.resolve(c);
			original.materializeIncremental(c, m, m.sql(), false, "old");
			var wrapped = traced(c, new ArrayList<>(), true, false);
			var e = MigrationModelExecutorResolver.resolve(wrapped);
			var failure = assertThrows(HsqlModelPublicationException.class, () -> e.materializeIncremental(wrapped, m,
					"SELECT 2 AS id,'two' AS label FROM (VALUES(0))", false, "new"));
			assertEquals(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
			assertEquals(2, number(c, "SELECT \"id\" FROM \"Order\""));
			assertEquals("new", original.incrementalState(c, m).fingerprint());
			assertTrue(c.getAutoCommit());
		}
	}

	@Test
	void unconfirmedRollbackDoesNotRunDdlOrRestoreAutoCommit() throws Exception {
		try (var c = open()) {
			var m = model(MigrationModel.Materialization.INCREMENTAL);
			var original = MigrationModelExecutorResolver.resolve(c);
			original.materializeIncremental(c, m, m.sql(), false, "old");
			sql(c, "ALTER TABLE \"Order\" ADD CHECK(\"id\">0)");
			var calls = new ArrayList<String>();
			var wrapped = traced(c, calls, false, true);
			var e = MigrationModelExecutorResolver.resolve(wrapped);
			var failure = assertThrows(HsqlModelPublicationException.class, () -> e.materializeIncremental(wrapped, m,
					"SELECT -1 AS id,'bad' AS label FROM (VALUES(0))", false, "new"));
			assertEquals(MigrationModelPublicationException.Outcome.ROLLBACK_UNCONFIRMED, failure.outcome());
			assertFalse(c.getAutoCommit());
			assertTrue(calls.stream().noneMatch(sql -> sql.startsWith("DROP TABLE")));
			c.rollback();
			c.setAutoCommit(true);
			assertEquals(1, number(c, "SELECT \"id\" FROM \"Order\""));
			assertEquals("old", original.incrementalState(c, m).fingerprint());
		}
	}

	@Test
	void preflightQueryCountDoesNotGrowWithOutputCount() throws Exception {
		try (var c = open()) {
			var calls = new ArrayList<String>();
			var wrapped = traced(c, calls, false, false);
			var e = MigrationModelExecutorResolver.resolve(wrapped);
			e.validateModels(wrapped, List.of(model(MigrationModel.Materialization.VIEW)));
			long one = calls.stream().filter(sql -> sql.startsWith("SELECT")).count();
			calls.clear();
			var many = new ArrayList<MigrationModel>();
			for (int i = 0; i < 20; i++)
				many.add(new MigrationModel("view" + i, "VALUES(1)", MigrationModel.Materialization.VIEW));
			e.validateModels(wrapped, many);
			assertEquals(one, calls.stream().filter(sql -> sql.startsWith("SELECT")).count());
			assertEquals(5, one);
		}
	}

	@Test
	void featureGateRejectsOlderServersReadOnlyAndNonBinaryCollations() throws Exception {
		try (var c = open()) {
			var meta = (DatabaseMetaData) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { DatabaseMetaData.class }, (p, m, a) -> {
						if (m.getName().equals("getDatabaseMinorVersion"))
							return 6;
						try {
							return m.invoke(c.getMetaData(), a);
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			var older = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (p, m, a) -> {
						if (m.getName().equals("getMetaData"))
							return meta;
						try {
							return m.invoke(c, a);
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			var e = MigrationModelExecutorResolver.resolve(c);
			var m = model(MigrationModel.Materialization.TABLE);
			assertThrows(IllegalArgumentException.class, () -> e.materialize(older, m, m.sql()));
			c.setReadOnly(true);
			assertThrows(IllegalArgumentException.class, () -> e.materialize(c, m, m.sql()));
			c.setReadOnly(false);
			sql(c, "SET DATABASE COLLATION SQL_TEXT_UCC");
			assertThrows(IllegalArgumentException.class, () -> e.materialize(c, m, m.sql()));
			assertEquals(0, number(c, "SELECT count(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME='Order'"));
		}
	}

	@Test
	void longParameterValuesAreNotTruncatedBeforeValidation() throws Exception {
		try (var c = open()) {
			var e = MigrationModelExecutorResolver.resolve(c);
			String value = "x" + " ".repeat(39999);
			var inferred = new MigrationModel("inferred", null, "SELECT /*value*/'x' AS v FROM (VALUES(0))",
					MigrationModel.Materialization.TABLE, Map.of("value", value));
			assertThrows(Exception.class, () -> e.materialize(c, inferred, inferred.sql()));
			var declared = new MigrationModel("wide", null, inferred.sql(), MigrationModel.Materialization.TABLE,
					inferred.parameters(),
					List.of(new MigrationModelColumn("v", DataType.VARCHAR, 50000L, null, false)), List.of());
			e.materialize(c, declared, declared.sql());
			assertEquals(value, scalar(c, "SELECT \"v\" FROM \"wide\""));
		}
	}

	@Test
	void preservesMixedCaseSchemasAndNamesWithoutChangingCurrentSchema() throws Exception {
		try (var c = open()) {
			sql(c, "CREATE SCHEMA \"Mart\" AUTHORIZATION DBA");
			var template = model(MigrationModel.Materialization.TABLE);
			var model = new MigrationModel("Order", "Mart", template.sql(), MigrationModel.Materialization.TABLE,
					Map.of(), template.columns(), template.primaryKey());
			var e = MigrationModelExecutorResolver.resolve(c);
			e.materialize(c, model, model.sql());
			e.materialize(c, model, model.sql());
			assertEquals(1, number(c, "SELECT count(*) FROM \"Mart\".\"Order\""));
			assertEquals("PUBLIC", c.getSchema());
			var reserved = new MigrationModel("_sqlapp_transform_state", "VALUES(1)",
					MigrationModel.Materialization.VIEW);
			assertThrows(IllegalArgumentException.class, () -> e.materialize(c, reserved, reserved.sql()));
		}
	}

	@Test
	void bindsOneShotStreamOnlyWhenEvaluatingTheQuery() throws Exception {
		try (var c = open()) {
			byte[] bytes = { 0, 1, 2, 0 };
			var e = MigrationModelExecutorResolver.resolve(c);
			var m = new MigrationModel("streamed", null,
					"SELECT CAST(/*payload*/X'' AS VARBINARY(8)) AS v FROM (VALUES(0))",
					MigrationModel.Materialization.TABLE, Map.of("payload", new java.io.ByteArrayInputStream(bytes)),
					List.of(new MigrationModelColumn("v", DataType.VARBINARY, 8L, null, false)), List.of());
			e.materialize(c, m, m.sql());
			try (var statement = c.createStatement();
					var rows = statement.executeQuery("SELECT \"v\" FROM \"streamed\"")) {
				assertTrue(rows.next());
				assertArrayEquals(bytes, rows.getBytes(1));
			}
		}
	}

}
