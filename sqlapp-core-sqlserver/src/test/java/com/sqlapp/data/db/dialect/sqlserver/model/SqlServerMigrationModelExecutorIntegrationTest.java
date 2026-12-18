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
	void invalidDeclaredPrecisionAndFixedWidthsAreRejected() throws Exception {
		try (var c = open()) {
			for (var type : List.of(DataType.DECIMAL, DataType.CHAR, DataType.NCHAR, DataType.BINARY)) {
				long length = type == DataType.DECIMAL ? 39 : 8001;
				var model = new MigrationModel("Order", schema, "SELECT 1 AS value",
						MigrationModel.Materialization.TABLE, Map.of(),
						List.of(new MigrationModelColumn("value", type, length, null, false)), List.of());
				assertThrows(IllegalArgumentException.class,
						() -> MigrationModelExecutorResolver.resolve(c).validateModels(c, List.of(model)));
			}
		}
	}

	@Test
	void boundStreamsUnicodeAndBinaryAreStagedWithoutMetadataConsumption() throws Exception {
		try (var c = open()) {
			String text = "漢字".repeat(3000);
			byte[] bytes = new byte[] { 1, 0, 2, 0 };
			var model = new MigrationModel("Order", schema,
					"SELECT /*text*/'x' AS textValue,/*bytes*/0x00 AS bytesValue", MigrationModel.Materialization.TABLE,
					Map.of("text", new java.io.StringReader(text), "bytes", new java.io.ByteArrayInputStream(bytes)));
			run(c, List.of(model), e -> e.materialize(c, model, model.sql()));
			assertEquals(text, scalar(c, "SELECT textValue FROM " + target()));
			assertArrayEquals(bytes, (byte[]) scalar(c, "SELECT bytesValue FROM " + target()));
		}
	}

	@Test
	void schemaLockTimeoutRollsBackAndRestoresSession() throws Exception {
		try (var c = open();
				var blocker = DriverManager.getConnection(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_URL"),
						System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_USER"),
						System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_PASSWORD"))) {
			var model = model(MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			long options = number(c, "SELECT @@OPTIONS"), timeout = number(c, "SELECT @@LOCK_TIMEOUT");
			long schemaId = number(c, "SELECT SCHEMA_ID(N'" + schema + "')");
			blocker.setAutoCommit(false);
			sql(blocker,
					"BEGIN TRANSACTION; DECLARE @r int; EXEC @r=sys.sp_getapplock @Resource=N'sqlapp-transform-schema:"
							+ schemaId
							+ "',@LockMode='Exclusive',@LockOwner='Transaction'; IF @r<0 THROW 50000,'Test lock failed',1;");
			var executor = MigrationModelExecutorResolver.resolve(c);
			c.setAutoCommit(false);
			try {
				assertThrows(java.sql.SQLTimeoutException.class,
						() -> executor.beginRun(c, List.of(model), MigrationModelExecutionSettings.DEFAULT));
			} finally {
				c.rollback();
				executor.endRun(c);
				c.setAutoCommit(true);
				blocker.rollback();
			}
			assertEquals(options, number(c, "SELECT @@OPTIONS"));
			assertEquals(timeout, number(c, "SELECT @@LOCK_TIMEOUT"));
		}
	}

	@Test
	void tableAndIncrementalSupportBothStorageModesAndKeysOnly() throws Exception {
		try (var c = open()) {
			for (var storage : List.of(MigrationModel.Storage.ROWSTORE, MigrationModel.Storage.COLUMNSTORE)) {
				var table = model(MigrationModel.Materialization.TABLE, storage);
				run(c, List.of(table), e -> e.materialize(c, table, table.sql()));
				run(c, List.of(table), e -> e.materialize(c, table, "SELECT 2 AS id,N'two' AS label"));
				assertEquals(2, number(c, "SELECT id FROM " + target()));
				sql(c, "DROP TABLE " + target());
				var key = new MigrationModel("Order", schema, "SELECT 1 AS id",
						MigrationModel.Materialization.INCREMENTAL, Map.of(),
						List.of(new MigrationModelColumn("id", DataType.INT, null, null, true)), List.of("id"),
						storage);
				run(c, List.of(key), e -> e.materializeIncremental(c, key, key.sql(), false, "keys"));
				run(c, List.of(key),
						e -> e.materializeIncremental(c, key, "SELECT 1 AS id UNION ALL SELECT 2", true, "keys"));
				assertEquals(2, number(c, "SELECT count(*) FROM " + target()));
				sql(c, "DROP TABLE " + target());
			}
		}
	}

	@Test
	void lossyScalarConversionsFailBeforePublication() throws Exception {
		try (var c = open()) {
			for (var example : List.of(new Object[] { DataType.INT, null, null, "CAST(1.5 AS decimal(3,1))" },
					new Object[] { DataType.DECIMAL, 5L, 1, "CAST(1.25 AS decimal(4,2))" },
					new Object[] { DataType.VARBINARY, 2L, null, "0x010200" },
					new Object[] { DataType.NVARCHAR, 1L, null, "N'aa'" },
					new Object[] { DataType.VARCHAR, 8L, null, "N'漢字'" })) {
				var model = new MigrationModel("Order", schema, "SELECT " + example[3] + " AS value",
						MigrationModel.Materialization.TABLE, Map.of(), List.of(new MigrationModelColumn("value",
								(DataType) example[0], (Long) example[1], (Integer) example[2], false)),
						List.of());
				assertThrows(Exception.class, () -> run(c, List.of(model), e -> e.materialize(c, model, model.sql())));
				assertEquals(0,
						number(c, "SELECT count(*) FROM sys.tables WHERE object_id=OBJECT_ID(N'" + target() + "')"));
			}
		}
	}

	@Test
	void addedTriggersAndSecurityPoliciesAreRejected() throws Exception {
		try (var c = open()) {
			var model = model(MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			run(c, List.of(model), e -> e.materialize(c, model, model.sql()));
			sql(c, "CREATE TRIGGER [" + schema + "].[block] ON " + target() + " AFTER INSERT AS RETURN");
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(model), e -> e.materialize(c, model, model.sql())));
			sql(c, "DROP TRIGGER [" + schema + "].[block]");
			sql(c, "CREATE FUNCTION [" + schema
					+ "].[filter](@id int) RETURNS TABLE WITH SCHEMABINDING AS RETURN SELECT 1 AS allowed WHERE @id=1");
			sql(c, "CREATE SECURITY POLICY [" + schema + "].[policy] ADD FILTER PREDICATE [" + schema
					+ "].[filter](id) ON " + target() + " WITH(STATE=ON)");
			assertThrows(IllegalArgumentException.class,
					() -> run(c, List.of(model), e -> e.materialize(c, model, model.sql())));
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
