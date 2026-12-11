/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.mysql.MySQLContainer;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

/** Explicit opt-in disposable containers only. No external credentials or databases. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class MySqlTransformIntegrationSupport {
	private MySQLContainer mysql;
	abstract String image();
	int lowerCaseTableNames() { return 0; }
	@BeforeAll
	void start() {
		mysql = ReusableTestcontainers.configure(new MySQLContainer(image())
				.withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_bin", "--default-time-zone=+00:00", "--lower-case-table-names=" + lowerCaseTableNames())
				.withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true")
				.withUrlParam("useServerPrepStmts", "true"));
		ReusableTestcontainers.start(mysql);
		try (var connection = mysql.createConnection("")) {
			System.out.println("Transform test server: " + connection.getMetaData().getDatabaseProductVersion());
		} catch (SQLException failure) { throw new IllegalStateException(failure); }
	}
	@AfterAll
	void stop() { if (mysql != null) ReusableTestcontainers.stop(mysql); }
	Connection connection() throws SQLException { return mysql.createConnection(""); }
	void sql(Connection connection, String text) throws SQLException { try (var statement = connection.createStatement()) { statement.execute(text); } }
	int integer(Connection connection, String text) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(text)) { assertTrue(rows.next()); return rows.getInt(1); }
	}
	MigrationModel model(String name, Materialization mode) {
		return new MigrationModel(name, null, "SELECT 1 AS id, 'first' AS label", mode, Map.of(), List.of(
				new MigrationModelColumn("id", DataType.INT, null, null, false),
				new MigrationModelColumn("label", DataType.VARCHAR, 24L, null, false)), List.of("id"));
	}
	@Test
	void tableRebuildPreservesDependentViewsAndUtf8Values() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model("table_output", Materialization.TABLE);
			executor.materialize(connection, model, model.sql());
			sql(connection, "CREATE VIEW child_view AS SELECT id,label FROM table_output");
			executor.materialize(connection, model, "SELECT 2 AS id, '日本語😀' AS label");
			assertEquals(2, integer(connection, "SELECT id FROM child_view"));
			try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT label FROM child_view")) {
				assertTrue(rows.next()); assertEquals("日本語😀", rows.getString(1));
			}
		}
	}
	@Test
	void incrementalAddsUpdatesAndRefreshesWithDurableLineage() throws Exception {
		var model = model("incremental_output", Materialization.INCREMENTAL);
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			executor.materializeIncremental(connection, model, model.sql(), false, "first");
		}
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertEquals("first", executor.incrementalState(connection, model).fingerprint());
			executor.materializeIncremental(connection, model, "SELECT 1 AS id, 'updated' AS label UNION ALL SELECT 2,'new'", true, "first");
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM incremental_output"));
			executor.materializeIncremental(connection, model, "SELECT 3 AS id, 'empty' AS label WHERE FALSE", true, "first");
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM incremental_output"));
			assertThrows(IllegalArgumentException.class, () -> executor.materializeIncremental(connection, model, model.sql(), true, "changed"));
			executor.materializeIncremental(connection, model, "SELECT 3 AS id, 'refresh' AS label", false, "changed");
			assertEquals(3, integer(connection, "SELECT id FROM incremental_output"));
			assertEquals("changed", executor.incrementalState(connection, model).fingerprint());
		}
	}
	@Test
	void managedViewsBuildTwiceWithoutEvaluatingTheirSelectAndRefuseUnmanagedViews() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("managed_view", "SELECT 1 AS id", Materialization.VIEW);
			executor.materialize(connection, model, model.sql());
			executor.materialize(connection, model, "SELECT 2 AS id");
			assertEquals(2, integer(connection, "SELECT id FROM managed_view"));
			sql(connection, "CREATE VIEW managed_child AS SELECT id FROM managed_view");
			assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, model, "SELECT 3 AS other"));
			assertEquals(2, integer(connection, "SELECT id FROM managed_child"));
			String lock = "transform_" + java.util.UUID.randomUUID();
			var deferred = new MigrationModel("deferred_view", "SELECT GET_LOCK('" + lock + "',0) AS answer", Materialization.VIEW);
			executor.materialize(connection, deferred, deferred.sql());
			assertEquals(1, integer(connection, "SELECT IS_FREE_LOCK('" + lock + "')"));
			sql(connection, "CREATE VIEW unmanaged_view AS SELECT 1 AS id");
			assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection,
					new MigrationModel("unmanaged_view", "SELECT 2 AS id", Materialization.VIEW), "SELECT 2 AS id"));
		}
	}

	@Test
	void scalarBoundariesRejectSilentFloatTemporalBinaryAndBooleanChanges() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var types = List.of(new MigrationModelColumn("v", DataType.REAL, null, null, false),
					new MigrationModelColumn("v", DataType.TIMESTAMP, 3L, null, false),
					new MigrationModelColumn("v", DataType.BINARY, 4L, null, false),
					new MigrationModelColumn("v", DataType.BOOLEAN, null, null, false),
					new MigrationModelColumn("v", DataType.INT, null, null, false));
			var queries = List.of("SELECT CAST(0.1 AS DOUBLE) AS v", "SELECT CAST('2026-01-01 00:00:00.123456' AS DATETIME(6)) AS v",
					"SELECT X'01' AS v", "SELECT 2 AS v", "SELECT '01' AS v");
			for (int i = 0; i < types.size(); i++) {
				var model = new MigrationModel("boundary_" + i, null, queries.get(i), Materialization.TABLE, Map.of(), List.of(types.get(i)), List.of());
				assertThrows(Exception.class, () -> executor.materialize(connection, model, model.sql()));
				assertEquals(0, integer(connection, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='boundary_" + i + "'"));
			}
			var nullable = model("nullable_output", Materialization.TABLE);
			executor.materialize(connection, nullable, "SELECT 1 AS id, NULL AS label");
			assertEquals(1, integer(connection, "SELECT COUNT(*) FROM nullable_output WHERE label IS NULL"));
		}
	}

	@Test
	void compositeKeysPreserveCaseAndTrailingSpacesUnderNoPadBinaryCollation() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("composite_output", null, "SELECT 1", Materialization.INCREMENTAL, Map.of(), List.of(
					new MigrationModelColumn("id", DataType.INT, null, null, false),
					new MigrationModelColumn("code", DataType.VARCHAR, 12L, null, false),
					new MigrationModelColumn("amount", DataType.INT, null, null, false)), List.of("id", "code"));
			executor.materializeIncremental(connection, model, "SELECT 1 AS id,'a' AS code,10 AS amount UNION ALL SELECT 1,'a ',20 UNION ALL SELECT 1,'A',30", false, "keys");
			executor.materializeIncremental(connection, model, "SELECT 1 AS id,'a ' AS code,40 AS amount", true, "keys");
			assertEquals(3, integer(connection, "SELECT COUNT(*) FROM composite_output"));
			assertEquals(40, integer(connection, "SELECT amount FROM composite_output WHERE code='a '"));
			assertEquals(10, integer(connection, "SELECT amount FROM composite_output WHERE code='a'"));
		}
	}

	@Test
	void lineageFailureAndUncertainCommitKeepTheirDifferentOutcomes() throws Exception {
		for (String fault : List.of("lineage", "commit", "rollback")) try (var connection = connection()) {
			var model = model("fault_" + fault, Materialization.INCREMENTAL);
			MigrationModelExecutorResolver.resolve(connection).materializeIncremental(connection, model, model.sql(), false, "old");
			var cleanup = new java.util.concurrent.atomic.AtomicInteger();
			Connection faulty = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class }, (proxy, method, args) -> {
				if (fault.equals("commit") && method.getName().equals("commit")) { connection.commit(); throw new SQLException("secret-row commit acknowledgement lost"); }
				if (fault.equals("rollback") && method.getName().equals("rollback")) throw new SQLException("secret-row rollback failed");
				if (method.getName().equals("prepareStatement")) {
					String query = args[0].toString();
					if (query.startsWith("DROP TEMPORARY")) cleanup.incrementAndGet();
					if (!fault.equals("commit") && query.startsWith("INSERT INTO") && query.contains("`_sqlapp_transform_state`"))
						throw new SQLException("secret-row lineage failure");
				}
				try { return method.invoke(connection, args); }
				catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
			});
			var executor = MigrationModelExecutorResolver.resolve(faulty);
			var failure = assertThrows(SQLException.class, () -> executor.materializeIncremental(faulty, model, "SELECT 2 AS id,'new' AS label", false, "new"));
			assertFalse(executor.describeFailure(failure).contains("secret-row"));
			if (fault.equals("rollback")) {
				assertEquals(com.sqlapp.data.db.dialect.mysql.model.MySqlModelPublicationException.Outcome.ROLLBACK_UNCONFIRMED,
						assertInstanceOf(com.sqlapp.data.db.dialect.mysql.model.MySqlModelPublicationException.class, failure).outcome());
				assertFalse(connection.getAutoCommit()); assertEquals(0, cleanup.get());
				connection.rollback(); connection.setAutoCommit(true);
			} else if (fault.equals("commit")) {
				assertEquals(com.sqlapp.data.db.dialect.mysql.model.MySqlModelPublicationException.Outcome.COMMIT_UNCERTAIN,
						assertInstanceOf(com.sqlapp.data.db.dialect.mysql.model.MySqlModelPublicationException.class, failure).outcome());
			}
			assertEquals(fault.equals("commit") ? 2 : 1, integer(connection, "SELECT id FROM " + model.name()));
			assertEquals(fault.equals("commit") ? "new" : "old", MigrationModelExecutorResolver.resolve(connection).incrementalState(connection, model).fingerprint());
		}
	}

	@Test
	void preflightRejectsNonInnoDbAndReferencingForeignKeysAndUsesConstantCatalogQueries() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var engine = model("engine_output", Materialization.TABLE);
			executor.materialize(connection, engine, engine.sql());
			sql(connection, "ALTER TABLE engine_output ENGINE=MyISAM");
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(engine)));
			var parent = model("fk_output", Materialization.TABLE);
			executor.materialize(connection, parent, parent.sql());
			sql(connection, "CREATE TABLE fk_child(id INT REFERENCES fk_output(id)) ENGINE=InnoDB");
			// MySQL ignores inline REFERENCES; use an explicit foreign-key constraint.
			sql(connection, "ALTER TABLE fk_child ADD CONSTRAINT fk_transform FOREIGN KEY(id) REFERENCES fk_output(id)");
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(parent)));
			var count = new java.util.concurrent.atomic.AtomicInteger();
			Connection counted = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class }, (proxy, method, args) -> {
				if (method.getName().equals("prepareStatement") && args[0].toString().startsWith("SELECT") && args[0].toString().contains("INFORMATION_SCHEMA.")) count.incrementAndGet();
				try { return method.invoke(connection, args); } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
			});
			var models = java.util.stream.IntStream.range(0, 8).mapToObj(i -> new MigrationModel("batch_" + i, "SELECT 1 AS id", Materialization.TABLE)).toList();
			executor.validateModels(counted, models);
			for (var model : models) executor.materialize(counted, model, model.sql());
			assertEquals(7, count.get());
		}
	}

	@Test
	void fixtureTextSurvivesNoBackslashEscapes() throws Exception {
		try (var connection = connection()) {
			sql(connection, "SET SESSION sql_mode=CONCAT(@@sql_mode,',NO_BACKSLASH_ESCAPES')");
			var executor = MigrationModelExecutorResolver.resolve(connection);
			String text = "日本語😀'\\\n";
			String fixture = executor.fixtureRelation(new com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture(List.of("text"), List.of(List.of(text)), null));
			try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT * FROM " + fixture + " AS fixture_rows")) {
				assertTrue(rows.next()); assertEquals(text, rows.getString(1));
			}
		}
	}
	@Test
	void commandBuildsTableIncrementalViewChainTwiceAndRefreshesChangedLineage(
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		var dataSource = new com.mysql.cj.jdbc.MysqlDataSource();
		dataSource.setURL(mysql.getJdbcUrl()); dataSource.setUser(mysql.getUsername()); dataSource.setPassword(mysql.getPassword());
		try (var connection = connection()) {
			sql(connection, "CREATE TABLE command_events(ID INT PRIMARY KEY,AMOUNT DECIMAL(8,2),REVISION INT) ENGINE=InnoDB");
			sql(connection, "INSERT INTO command_events VALUES(1,10.25,1)");
			String yaml = """
					sources:
					  - name: raw
					    table: command_events
					models:
					  - name: COMMAND_STAGE
					    materialized: table
					    query: SELECT ID,AMOUNT,REVISION FROM /*$source*/raw
					  - name: COMMAND_FACT
					    materialized: incremental
					    columns:
					      - {name: ID, type: INT}
					      - {name: AMOUNT, type: "DECIMAL(8,2)"}
					      - {name: REVISION, type: INT}
					    primaryKey: [ID]
					    query: |
					      SELECT ID,AMOUNT,REVISION FROM /*$ref*/COMMAND_STAGE
					      /*if isIncremental*/
					      WHERE REVISION > (SELECT COALESCE(MAX(REVISION),0) FROM /*$ref*/COMMAND_FACT)
					      /*end*/
					    dataTests:
					      - expression: AMOUNT > 0
					  - name: COMMAND_TOTAL
					    query: SELECT SUM(AMOUNT) AS AMOUNT FROM /*$ref*/COMMAND_FACT
					unitTests:
					  - name: first-build
					    model: COMMAND_FACT
					    given:
					      COMMAND_STAGE:
					        columns: [ID,AMOUNT,REVISION]
					        rows: [[1,10.25,1]]
					    expect:
					      rows: [[1,10.25,1]]
					""";
			var file = directory.resolve("models.yaml");
			java.nio.file.Files.writeString(file, yaml, java.nio.charset.StandardCharsets.UTF_8);
			for (int i = 0; i < 2; i++) {
				var command = new com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand();
				command.setDataSource(dataSource); command.setCloseDataSource(false); command.setConfigurationFile(file.toFile()); command.run();
				assertTrue(command.getResult().isSuccess()); assertFalse(command.getResult().transactional());
				if (i == 0) {
					sql(connection, "UPDATE command_events SET AMOUNT=20.25,REVISION=2");
					sql(connection, "INSERT INTO command_events VALUES(2,30.50,2)");
				}
			}
			try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT AMOUNT FROM COMMAND_TOTAL")) {
				assertTrue(rows.next()); assertEquals(new java.math.BigDecimal("50.75"), rows.getBigDecimal(1));
			}
			// Change the query, which must change incremental lineage independently of data tests.
			java.nio.file.Files.writeString(file, yaml.replace("SELECT ID,AMOUNT,REVISION FROM /*$ref*/COMMAND_STAGE", "SELECT ID,AMOUNT+1 AS AMOUNT,REVISION FROM /*$ref*/COMMAND_STAGE")
					, java.nio.charset.StandardCharsets.UTF_8);
			var changed = new com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand();
			changed.setDataSource(dataSource); changed.setCloseDataSource(false); changed.setConfigurationFile(file.toFile());
			changed.setUnitTestsEnabled(false);
			assertThrows(RuntimeException.class, changed::run);
			changed.setFullRefresh(true); changed.run(); assertTrue(changed.getResult().isSuccess());
		}
	}

	@Test
	void pipelinePublishesModelsThroughTheExistingTransferWorkflow(
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		var dataSource = new com.mysql.cj.jdbc.MysqlDataSource();
		dataSource.setURL(mysql.getJdbcUrl()); dataSource.setUser(mysql.getUsername()); dataSource.setPassword(mysql.getPassword());
		var target = new org.hsqldb.jdbc.JDBCDataSource();
		target.setUrl("jdbc:hsqldb:mem:" + java.util.UUID.randomUUID()); target.setUser("SA"); target.setPassword("");
		java.nio.file.Files.writeString(directory.resolve("models.yaml"), """
				models:
				  - name: PIPE_OUT
				    materialized: table
				    columns:
				      - {name: ID, type: INT}
				    primaryKey: [ID]
				    query: SELECT 42 AS ID
				    dataTests:
				      - rowCount: {min: 1, max: 1}
				""", java.nio.charset.StandardCharsets.UTF_8);
		java.nio.file.Files.writeString(directory.resolve("publish.yaml"), """
				formatVersion: 1
				source: work
				target: dst
				tables: [PIPE_OUT]
				schemaMode: CREATE_MISSING
				""", java.nio.charset.StandardCharsets.UTF_8);
		java.nio.file.Files.writeString(directory.resolve("pipeline.yaml"), "formatVersion: 1\nmodels: models.yaml\npublish: publish.yaml\n", java.nio.charset.StandardCharsets.UTF_8);
		var command = new com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand();
		command.setConfigurationFile(directory.resolve("pipeline.yaml").toFile());
		command.setWorkspaceDirectory(directory.resolve("runs").toFile());
		var targetDdl = new java.util.ArrayList<String>();
		javax.sql.DataSource tracedTarget = (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { javax.sql.DataSource.class }, (proxy, method, args) -> {
			try {
				Object result = method.invoke(target, args);
				if (result instanceof Connection connection) return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class }, (p, m, a) -> {
					if (m.getName().equals("prepareStatement") && a[0].toString().startsWith("CREATE")) targetDdl.add(a[0].toString());
					try {
						Object statement = m.invoke(connection, a);
						if (m.getName().equals("createStatement")) return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { java.sql.Statement.class }, (sp, sm, sa) -> {
							if (sm.getName().startsWith("execute") && sa != null && sa.length > 0 && sa[0] instanceof String text) targetDdl.add(text);
							try { return sm.invoke(statement, sa); } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
						});
						return statement;
					} catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
				});
				return result;
			} catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
		});
		command.setDataSource(dataSource); command.setTargetDataSource(tracedTarget); command.setCloseDataSource(false);
		try {
			command.run(); // review, without mutations
			command.setExpectedConfigurationFingerprint(command.getConfigurationFingerprint()); command.setAllowExecution(true); command.run();
			assertEquals(com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.Status.SUCCEEDED, command.getReport().status());
			try (var connection = target.getConnection()) { assertEquals(42, integer(connection, "SELECT ID FROM PIPE_OUT")); }
		} catch (RuntimeException failure) { System.out.println("Target schema DDL: " + targetDdl); throw failure; }
		finally { try (var connection = target.getConnection()) { sql(connection, "SHUTDOWN"); } }
	}

	@Test
	void reservedColumnNamesAreQuotedInSchemaFactoriesAndIncrementalUpdates() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("quoted_output", null, "SELECT 1 AS `select`", Materialization.INCREMENTAL, Map.of(),
					List.of(new MigrationModelColumn("select", DataType.INT, null, null, false)), List.of("select"));
			executor.materializeIncremental(connection, model, model.sql(), false, "quoted");
			executor.materializeIncremental(connection, model, "SELECT 2 AS `select`", true, "quoted");
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM quoted_output"));
			assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection,
					new MigrationModel("bad_alias_output", "SELECT 1 AS `bad name`", Materialization.TABLE), "SELECT 1 AS `bad name`"));
		}
	}

	@Test
	void invalidDeltaLeavesRowsAndLineageUnchanged() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model("invalid_output", Materialization.INCREMENTAL);
			executor.materializeIncremental(connection, model, model.sql(), false, "f");
			for (String invalid : List.of("SELECT 1.1 AS id, 'rounding' AS label", "SELECT 2 AS id, REPEAT('x',30) AS label",
					"SELECT NULL AS id, 'null' AS label", "SELECT 2 AS id, 'a' AS label UNION ALL SELECT 2,'b'")) {
				assertThrows(Exception.class, () -> executor.materializeIncremental(connection, model, invalid, true, "f"));
				assertEquals(1, integer(connection, "SELECT id FROM invalid_output"));
				assertEquals("f", executor.incrementalState(connection, model).fingerprint());
			}
		}
	}
}
