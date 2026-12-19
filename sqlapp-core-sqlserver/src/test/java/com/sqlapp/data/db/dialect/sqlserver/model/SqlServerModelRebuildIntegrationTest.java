/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.model;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.jdbc.bulk.*;

@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_SQLSERVER_MODELS_URL", matches = ".+")
class SqlServerModelRebuildIntegrationTest {
	private final String schema = "rebuild_" + UUID.randomUUID().toString().replace("-", "");
	private static final MigrationModelExecutionSettings REBUILD = new MigrationModelExecutionSettings(
			MigrationModelExecutionSettings.Replacement.AUTO, null, true);

	private Connection open() throws Exception {
		var c = DriverManager.getConnection(System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_URL"),
				System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_USER"),
				System.getenv("SQLAPP_TEST_SQLSERVER_MODELS_PASSWORD"));
		sql(c, "CREATE SCHEMA [" + schema + "]");
		return c;
	}

	private String relation(String name) {
		return "[" + schema + "].[" + name + "]";
	}

	private void sql(Connection c, String sql) throws Exception {
		try (var s = c.createStatement()) {
			s.execute(sql);
		}
	}

	private long number(Connection c, String sql) throws Exception {
		try (var s = c.createStatement(); var r = s.executeQuery(sql)) {
			r.next();
			return r.getLong(1);
		}
	}

	private MigrationModel table(int width, MigrationModel.Materialization kind, MigrationModel.Storage storage) {
		return new MigrationModel("Order", schema, "SELECT 1 AS id,N'one' AS label", kind, Map.of(),
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("label", DataType.NVARCHAR, (long) width, null, false)),
				List.of("id"), storage);
	}

	private MigrationModel view(String name, String input) {
		return new MigrationModel(name, schema, "SELECT * FROM " + relation(input), MigrationModel.Materialization.VIEW,
				Map.of());
	}

	@FunctionalInterface
	private interface Work {
		void run(MigrationModelExecutor e) throws Exception;
	}

	private MigrationModelExecutor run(Connection c, List<MigrationModel> models,
			MigrationModelExecutionSettings settings, Work work) throws Exception {
		var e = MigrationModelExecutorResolver.resolve(c);
		e.reviewModels(c, models, settings);
		c.setAutoCommit(false);
		try {
			e.beginRun(c, models, settings);
			work.run(e);
			c.commit();
		} catch (Exception failure) {
			c.rollback();
			throw failure;
		} finally {
			e.endRun(c);
			c.setAutoCommit(true);
		}
		return e;
	}

	private void build(Connection c, MigrationModelExecutor e, List<MigrationModel> models) throws Exception {
		for (var m : models)
			if (m.isIncremental())
				e.materializeIncremental(c, m, m.sql(), false, "lineage");
			else
				e.materialize(c, m, m.sql());
	}

	@Test
	void rebuildsStorageAndColumnsWithSelectedNestedViewsAndReportsLosses() throws Exception {
		try (var c = open()) {
			var old = table(8, MigrationModel.Materialization.TABLE, MigrationModel.Storage.ROWSTORE);
			var child = view("child", "Order");
			var nested = view("nested", "child");
			var initial = List.of(old, child, nested);
			run(c, initial, MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, initial));
			long id = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			sql(c, "CREATE INDEX extra ON " + relation("Order") + "(label)");
			sql(c, "CREATE STATISTICS extra_stats ON " + relation("Order") + "(label)");
			sql(c, "ALTER TABLE " + relation("Order") + " ADD CONSTRAINT check_id CHECK(id>0)");
			sql(c, "GRANT SELECT ON " + relation("Order") + " TO public");
			sql(c, "EXEC sys.sp_addextendedproperty @name=N'MS_Description',@value=N'kept until rebuild',@level0type=N'SCHEMA',@level0name=N'"
					+ schema + "',@level1type=N'TABLE',@level1name=N'Order'");
			var changed = table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.COLUMNSTORE);
			var models = List.of(changed, child, nested);
			var executor = MigrationModelExecutorResolver.resolve(c);
			String review = String.join("\n", executor.reviewModels(c, models, REBUILD));
			assertTrue(review.contains("extra"));
			assertTrue(review.contains("MS_Description"));
			assertTrue(review.contains("permission"));
			assertTrue(review.contains("nested"));
			assertTrue(review.contains("statistics"));
			assertTrue(review.contains("check_id"));
			assertEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
			var result = run(c, models, REBUILD, e -> build(c, e, models));
			assertNotEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
			assertEquals(1, number(c, "SELECT id FROM " + relation("nested")));
			assertEquals(1, number(c, "SELECT count(*) FROM sys.indexes WHERE object_id=OBJECT_ID(N'"
					+ relation("Order") + "') AND type=5"));
			assertTrue(result.buildNote(changed).contains("extra"));
		}
	}

	@Test
	void refusesUnselectedViewsRoutinesAndSynonymsBeforeDropping() throws Exception {
		try (var c = open()) {
			var old = table(8, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			var child = view("child", "Order");
			var initial = List.of(old, child);
			run(c, initial, MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, initial));
			var changed = table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			assertThrows(IllegalArgumentException.class,
					() -> MigrationModelExecutorResolver.resolve(c).reviewModels(c, List.of(changed), REBUILD));
			assertThrows(IllegalArgumentException.class,
					() -> MigrationModelExecutorResolver.resolve(c).reviewModels(c, List.of(child, changed), REBUILD));
			for (String declaration : List.of(
					"CREATE VIEW " + relation("external") + " AS SELECT * FROM " + relation("Order"),
					"CREATE VIEW " + relation("external") + " WITH SCHEMABINDING AS SELECT id FROM "
							+ relation("Order"),
					"CREATE VIEW " + relation("external") + " WITH ENCRYPTION AS SELECT id FROM " + relation("Order"),
					"CREATE PROCEDURE " + relation("external") + " AS SELECT * FROM " + relation("Order"),
					"CREATE SYNONYM " + relation("external") + " FOR " + relation("Order"))) {
				sql(c, declaration);
				assertThrows(IllegalArgumentException.class, () -> MigrationModelExecutorResolver.resolve(c)
						.reviewModels(c, List.of(changed, child), REBUILD));
				String kind = declaration.split(" ")[1];
				sql(c, "DROP " + kind + " " + relation("external"));
			}
			assertEquals(1, number(c, "SELECT id FROM " + relation("child")));
		}
	}

	@Test
	void kindChangesAndFailedDependentBuildRollbackDdlAndPermissions() throws Exception {
		try (var c = open()) {
			var old = table(8, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			var child = view("child", "Order");
			var initial = List.of(old, child);
			run(c, initial, MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, initial));
			sql(c, "GRANT SELECT ON " + relation("Order") + " TO public");
			long id = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			var asView = new MigrationModel("Order", schema, "SELECT 2 AS id", MigrationModel.Materialization.VIEW,
					Map.of());
			var models = List.of(asView, child);
			assertThrows(Exception.class, () -> run(c, models, REBUILD, e -> {
				e.materialize(c, asView, asView.sql());
				e.materialize(c, child, "SELECT * FROM missing");
			}));
			assertEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
			assertEquals(1, number(c, "SELECT id FROM " + relation("child")));
			assertEquals(1, number(c, "SELECT count(*) FROM sys.database_permissions WHERE major_id=" + id
					+ " AND grantee_principal_id=DATABASE_PRINCIPAL_ID('public')"));
			run(c, models, REBUILD, e -> build(c, e, models));
			assertEquals(2, number(c, "SELECT id FROM " + relation("child")));
			run(c, initial, REBUILD, e -> build(c, e, initial));
			assertEquals(1, number(c, "SELECT id FROM " + relation("child")));
		}
	}

	@Test
	void incrementalSchemaChangesRequireFullRefreshAndPreserveCompatibleOutputs() throws Exception {
		try (var c = open()) {
			var old = table(8, MigrationModel.Materialization.INCREMENTAL, MigrationModel.Storage.DEFAULT);
			run(c, List.of(old), MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, List.of(old)));
			long id = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			run(c, List.of(old), REBUILD, e -> e.materializeIncremental(c, old, old.sql(), true, "lineage"));
			assertEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
			var changed = table(16, MigrationModel.Materialization.INCREMENTAL, MigrationModel.Storage.DEFAULT);
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(changed), REBUILD,
					e -> e.materializeIncremental(c, changed, changed.sql(), true, "lineage")));
			run(c, List.of(changed), REBUILD, e -> build(c, e, List.of(changed)));
			assertNotEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
		}
	}

	@Test
	void inferredColumnAndKeyChangesRebuildOnlyAfterAValidStage() throws Exception {
		try (var c = open()) {
			var old = new MigrationModel("Order", schema, "SELECT 1 AS id", MigrationModel.Materialization.TABLE,
					Map.of());
			run(c, List.of(old), MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, List.of(old)));
			long id = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			var changed = new MigrationModel("Order", schema, "SELECT 1 AS id,CAST(2 AS bigint) AS extra",
					MigrationModel.Materialization.TABLE, Map.of());
			assertThrows(IllegalArgumentException.class, () -> run(c, List.of(changed),
					MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, List.of(changed))));
			run(c, List.of(changed), REBUILD, e -> build(c, e, List.of(changed)));
			assertNotEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
			var keyed = new MigrationModel("Order", schema, "SELECT 1 AS id,N'one' AS label",
					MigrationModel.Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("label", DataType.NVARCHAR, 8L, null, true)),
					List.of("id", "label"));
			run(c, List.of(keyed), REBUILD, e -> build(c, e, List.of(keyed)));
			assertEquals(2, number(c,
					"SELECT count(*) FROM sys.index_columns ic JOIN sys.indexes i ON i.object_id=ic.object_id AND i.index_id=ic.index_id WHERE i.object_id=OBJECT_ID(N'"
							+ relation("Order") + "') AND i.is_primary_key=1 AND ic.key_ordinal>0"));
			long keyedId = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			assertThrows(Exception.class, () -> run(c,
					List.of(table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT)), REBUILD,
					e -> e.materialize(c,
							table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT),
							"SELECT NULL AS id,N'bad' AS label")));
			assertEquals(keyedId, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
		}
	}

	@Test
	void catalogInventoryUsesThreeQueriesForManyObjects() throws Exception {
		try (var c = open()) {
			for (int i = 0; i < 12; i++)
				sql(c, "CREATE TABLE " + relation("raw" + i) + "(id int)");
			var count = new java.util.concurrent.atomic.AtomicInteger();
			var proxy = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (p, m, args) -> {
						try {
							Object result = m.invoke(c, args);
							if (m.getName().equals("createStatement"))
								return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
										new Class<?>[] { java.sql.Statement.class }, (sp, sm, sa) -> {
											if (sm.getName().equals("executeQuery"))
												count.incrementAndGet();
											try {
												return sm.invoke(result, sa);
											} catch (java.lang.reflect.InvocationTargetException failure) {
												throw failure.getCause();
											}
										});
							return result;
						} catch (java.lang.reflect.InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
			SqlServerModelRebuild.read(proxy);
			assertEquals(3, count.get());
		}
	}

	@Test
	void missingDropPrivilegesRefuseBeforeAnyDdl() throws Exception {
		try (var c = open()) {
			var old = table(8, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			run(c, List.of(old), MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, List.of(old)));
			long id = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			String user = "reader_" + UUID.randomUUID().toString().replace("-", "");
			sql(c, "CREATE USER [" + user + "] WITHOUT LOGIN");
			sql(c, "GRANT VIEW DEFINITION TO [" + user + "]");
			sql(c, "GRANT SELECT ON sys.sql_expression_dependencies TO [" + user + "]");
			sql(c, "EXECUTE AS USER=N'" + user + "'");
			try {
				var changed = table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
				var failure = assertThrows(IllegalArgumentException.class,
						() -> MigrationModelExecutorResolver.resolve(c).reviewModels(c, List.of(changed), REBUILD));
				assertTrue(failure.getMessage().contains("needs ALTER"), failure.getMessage());
			} finally {
				sql(c, "REVERT");
			}
			assertEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
		}
	}

	@Test
	void missingDependencyCatalogReadPermissionRefusesBeforeAnyDdl() throws Exception {
		try (var c = open()) {
			var old = table(8, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			run(c, List.of(old), MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, List.of(old)));
			long id = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			String user = "builder_" + UUID.randomUUID().toString().replace("-", "");
			sql(c, "CREATE USER [" + user + "] WITHOUT LOGIN");
			sql(c, "GRANT VIEW DEFINITION TO [" + user + "]");
			sql(c, "GRANT ALTER ON SCHEMA::[" + schema + "] TO [" + user + "]");
			sql(c, "DENY SELECT ON sys.sql_expression_dependencies TO [" + user + "]");
			sql(c, "EXECUTE AS USER=N'" + user + "'");
			try {
				var changed = table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
				assertThrows(java.sql.SQLException.class,
						() -> MigrationModelExecutorResolver.resolve(c).reviewModels(c, List.of(changed), REBUILD));
			} finally {
				sql(c, "REVERT");
			}
			assertEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
		}
	}

	@Test
	void metadataDenialCannotHideAnUnmanagedDependent() throws Exception {
		try (var c = open()) {
			var old = table(8, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			run(c, List.of(old), MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, List.of(old)));
			long id = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			String hidden = schema + "_hidden", user = "restricted_" + UUID.randomUUID().toString().replace("-", "");
			sql(c, "CREATE SCHEMA [" + hidden + "]");
			sql(c, "CREATE VIEW [" + hidden + "].[external] AS SELECT * FROM " + relation("Order"));
			sql(c, "CREATE USER [" + user + "] WITHOUT LOGIN");
			sql(c, "GRANT VIEW DEFINITION TO [" + user + "]");
			sql(c, "GRANT SELECT ON sys.sql_expression_dependencies TO [" + user + "]");
			sql(c, "GRANT ALTER ON SCHEMA::[" + schema + "] TO [" + user + "]");
			sql(c, "DENY VIEW DEFINITION ON SCHEMA::[" + hidden + "] TO [" + user + "]");
			sql(c, "EXECUTE AS USER=N'" + user + "'");
			try {
				assertEquals(1, number(c, "SELECT HAS_PERMS_BY_NAME(DB_NAME(),'DATABASE','VIEW DEFINITION')"));
				var changed = table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
				var failure = assertThrows(IllegalArgumentException.class,
						() -> MigrationModelExecutorResolver.resolve(c).reviewModels(c, List.of(changed), REBUILD));
				assertTrue(failure.getMessage().contains("metadata is incomplete")
						|| failure.getMessage().contains("not a selected managed VIEW"), failure.getMessage());
			} finally {
				sql(c, "REVERT");
			}
			assertEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
			assertEquals(1, number(c, "SELECT id FROM [" + hidden + "].[external]"));
		}
	}

	@Test
	void nonOwnerWithRequiredPermissionsCanRebuildSelectedViews() throws Exception {
		try (var c = open()) {
			var old = table(8, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			var child = view("child", "Order");
			var initial = List.of(old, child);
			run(c, initial, MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, initial));
			long id = number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')");
			String user = "builder_" + UUID.randomUUID().toString().replace("-", "");
			sql(c, "CREATE USER [" + user + "] WITHOUT LOGIN");
			sql(c, "GRANT VIEW DEFINITION TO [" + user + "]");
			sql(c, "GRANT SELECT ON sys.sql_expression_dependencies TO [" + user + "]");
			sql(c, "GRANT CREATE TABLE,CREATE VIEW TO [" + user + "]");
			sql(c, "GRANT ALTER,SELECT,INSERT,UPDATE,DELETE ON SCHEMA::[" + schema + "] TO [" + user + "]");
			sql(c, "EXECUTE AS USER=N'" + user + "'");
			try {
				var changed = table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.COLUMNSTORE);
				var selected = List.of(changed, child);
				var result = run(c, selected, REBUILD, e -> build(c, e, selected));
				assertNotNull(result.buildNote(changed));
			} finally {
				sql(c, "REVERT");
			}
			assertNotEquals(id, number(c, "SELECT OBJECT_ID(N'" + relation("Order") + "')"));
			assertEquals(1, number(c, "SELECT id FROM " + relation("child")));
			assertEquals(1, number(c, "SELECT count(*) FROM sys.indexes WHERE object_id=OBJECT_ID(N'"
					+ relation("Order") + "') AND type=5"));
		}
	}

	@Test
	void sharedDependentViewIsRecreatedAfterBothRoots() throws Exception {
		try (var c = open()) {
			var left = table(8, MigrationModel.Materialization.TABLE, MigrationModel.Storage.DEFAULT);
			var right = new MigrationModel("rightSide", schema, "SELECT 1 AS id", MigrationModel.Materialization.TABLE,
					Map.of());
			var shared = new MigrationModel("shared", schema,
					"SELECT l.id FROM " + relation("Order") + " l JOIN " + relation("rightSide") + " r ON l.id=r.id",
					MigrationModel.Materialization.VIEW, Map.of());
			var initial = List.of(left, right, shared);
			run(c, initial, MigrationModelExecutionSettings.DEFAULT, e -> build(c, e, initial));
			var nextLeft = table(16, MigrationModel.Materialization.TABLE, MigrationModel.Storage.COLUMNSTORE);
			var nextRight = new MigrationModel("rightSide", schema, "SELECT 1 AS id,2 AS extra",
					MigrationModel.Materialization.TABLE, Map.of());
			var changed = List.of(nextLeft, nextRight, shared);
			run(c, changed, REBUILD, e -> build(c, e, changed));
			assertEquals(1, number(c, "SELECT id FROM " + relation("shared")));
			var rowstore = List.of(left, nextRight, shared);
			run(c, rowstore, REBUILD, e -> build(c, e, rowstore));
			assertEquals(0, number(c, "SELECT count(*) FROM sys.indexes WHERE object_id=OBJECT_ID(N'"
					+ relation("Order") + "') AND type=5"));
		}
	}
}
