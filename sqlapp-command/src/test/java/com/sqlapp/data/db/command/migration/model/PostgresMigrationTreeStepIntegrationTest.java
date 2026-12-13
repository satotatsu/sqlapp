/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;
import com.sqlapp.data.schemas.migration.MigrationModelSource;
import com.sqlapp.data.schemas.migration.MigrationTransformPlan;
import com.sqlapp.data.schemas.migration.MigrationTreeStep;
import com.sqlapp.data.schemas.migration.MigrationTreeStep.Replacement;
import com.sqlapp.data.schemas.migration.MigrationTreeStep.TableName;
import com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.TransactionOutcome;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Opt-in PostgreSQL integration of tree steps (Transform delivery 2). Creates
 * only a uniquely named test schema.
 */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_POSTGRES_MODELS_URL", matches = ".+")
class PostgresMigrationTreeStepIntegrationTest {
	HikariDataSource database;
	String schema;

	@BeforeEach
	void connect() throws Exception {
		database = new HikariDataSource();
		database.setJdbcUrl(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_URL"));
		database.setUsername(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_USER"));
		database.setPassword(System.getenv("SQLAPP_TEST_POSTGRES_MODELS_PASSWORD"));
		database.setMaximumPoolSize(3);
		schema = "tree_" + UUID.randomUUID().toString().replace("-", "");
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + schema + ".raw(id integer primary key, value integer)");
		sql("INSERT INTO " + schema + ".raw VALUES (1,10),(2,20)");
		sql("CREATE TABLE " + schema + ".orders(id integer primary key, total integer)");
		sql("CREATE TABLE " + schema + ".order_lines(order_id integer references " + schema
				+ ".orders(id), line integer, amount integer, primary key(order_id, line))");
	}

	@AfterEach
	void close() throws Exception {
		if (database != null) {
			try {
				sql("DROP SCHEMA " + schema + " CASCADE");
			} finally {
				database.close();
			}
		}
	}

	void sql(String sql) throws Exception {
		try (var connection = database.getConnection(); var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	Object scalar(String sql) throws Exception {
		try (var connection = database.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getObject(1);
		}
	}

	List<Table> tables() throws Exception {
		try (var connection = database.getConnection()) {
			var read = SchemaUtils.getSchema(connection, schema, "orders", "order_lines").orElseThrow();
			return List.of(read.getTables().get("orders"), read.getTables().get("order_lines"));
		}
	}

	/** Explodes every source row into one order with two lines. */
	MigrationTreeStep step(Replacement replacement, int failAt) throws Exception {
		var tables = tables();
		Table orders = tables.get(0), lines = tables.get(1);
		return new MigrationTreeStep("explode", "1", List.of("input"),
				List.of(TableName.of(schema, "orders"), TableName.of(schema, "order_lines")), replacement, tables,
				(session, context) -> {
					try (var statement = context.connection().createStatement();
							var rows = statement
									.executeQuery("SELECT id, value FROM " + context.relation("input") + " ORDER BY id")) {
						while (rows.next()) {
							int id = rows.getInt(1), value = rows.getInt(2);
							if (id == failAt)
								throw new IllegalStateException("business failure at " + id);
							var order = session.newRow(orders);
							order.put("id", id);
							order.put("total", value * 2);
							order.insert();
							for (int line = 1; line <= 2; line++) {
								var child = session.newRow(lines);
								child.put("order_id", id);
								child.put("line", line);
								child.put("amount", value);
								child.insert();
							}
						}
					}
				});
	}

	MigrationTransformPlan plan(MigrationTreeStep step) {
		var models = MigrationModelPlan.of(List.of(
				new MigrationModel("input", schema, "SELECT id, value FROM " + schema + ".raw",
						MigrationModel.Materialization.VIEW, Map.of()),
				new MigrationModel("summary", schema, "SELECT sum(amount) AS amount FROM /*$source('lines')*/x",
						MigrationModel.Materialization.TABLE, Map.of())),
				List.of(MigrationModelSource.table("lines", schema, "order_lines")));
		return MigrationTransformPlan.of(models, List.of(step));
	}

	MigrationModelRunner.Result run(MigrationTransformPlan plan) throws Exception {
		try (var connection = database.getConnection()) {
			return MigrationModelRunner.run(connection, plan, MigrationModelRunner.Options.DEFAULT);
		}
	}

	@Test
	void stepRunsBetweenModelsInOneTransactionAndReplacesItsTables() throws Exception {
		var plan = plan(step(Replacement.REPLACE, -1));
		assertEquals(List.of("input", "explode", "summary"),
				plan.nodes().stream().map(MigrationTransformPlan.Node::name).toList());
		for (int run = 0; run < 2; run++) {
			var result = run(plan);
			assertTrue(result.isSuccess(), result.failures().toString());
			var step = result.models().get(1);
			assertTrue(step.isTreeStep());
			assertNotNull(step.tree());
			// Rows do not accumulate across runs.
			assertEquals(2L, scalar("SELECT count(*) FROM " + schema + ".orders"));
			assertEquals(4L, scalar("SELECT count(*) FROM " + schema + ".order_lines"));
			assertEquals("60", scalar("SELECT amount FROM " + schema + ".summary").toString());
		}
		// A later failure rolls back the step's rows and the models together.
		sql("UPDATE " + schema + ".raw SET value = value + 1");
		var failing = plan(step(Replacement.REPLACE, 2));
		var result = run(failing);
		assertFalse(result.isSuccess());
		assertEquals(MigrationModelRunner.Status.FAILED, result.models().get(1).status());
		assertEquals(MigrationModelRunner.Status.SKIPPED, result.models().get(2).status());
		assertEquals("20", scalar("SELECT total FROM " + schema + ".orders WHERE id = 1").toString());
		assertEquals("60", scalar("SELECT amount FROM " + schema + ".summary").toString());
	}

	@Test
	void rolledBackStepKeepsItsTreeEvidence() throws Exception {
		var models = MigrationModelPlan.of(List.of(
				new MigrationModel("input", schema, "SELECT id, value FROM " + schema + ".raw",
						MigrationModel.Materialization.VIEW, Map.of()),
				new MigrationModel("summary", schema, "SELECT missing_column FROM /*$source('lines')*/x",
						MigrationModel.Materialization.TABLE, Map.of())),
				List.of(MigrationModelSource.table("lines", schema, "order_lines")));
		var result = run(MigrationTransformPlan.of(models, List.of(step(Replacement.REPLACE, -1))));
		assertFalse(result.isSuccess());
		var step = result.models().get(1);
		assertEquals("explode", step.name());
		assertEquals(MigrationModelRunner.Status.ROLLED_BACK, step.status());
		assertNotNull(step.tree(), "the step's evidence must survive the rollback");
		assertTrue(step.tree().successful());
		assertEquals(TransactionOutcome.PENDING, step.tree().remainingTransaction());
		assertFalse(step.tree().operations().isEmpty());
		assertEquals(MigrationModelRunner.Status.FAILED, result.models().get(2).status());
		assertEquals(0L, scalar("SELECT count(*) FROM " + schema + ".orders"));
	}

	@Test
	void appendKeepsRowsAndReplaceRefusesDeletesThatReachOtherTables() throws Exception {
		sql("INSERT INTO " + schema + ".orders VALUES (9, 0)");
		assertTrue(run(plan(step(Replacement.APPEND, -1))).isSuccess());
		assertEquals(3L, scalar("SELECT count(*) FROM " + schema + ".orders"));
		sql("DELETE FROM " + schema + ".order_lines");
		sql("DELETE FROM " + schema + ".orders WHERE id <> 9");

		for (String setup : List.of(
				"CREATE TABLE %1$s.audit(order_id integer references %1$s.orders(id) ON DELETE CASCADE)",
				"CREATE FUNCTION %1$s.f() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN OLD; END';"
						+ " CREATE TRIGGER t BEFORE DELETE ON %1$s.orders FOR EACH ROW EXECUTE FUNCTION %1$s.f()",
				"CREATE RULE r AS ON DELETE TO %1$s.order_lines DO ALSO NOTIFY x",
				"ALTER TABLE %1$s.orders ADD COLUMN line_ref integer; ALTER TABLE %1$s.orders ADD CONSTRAINT back"
						+ " FOREIGN KEY (id, line_ref) REFERENCES %1$s.order_lines(order_id, line)")) {
			sql(setup.formatted(schema));
			var failure = assertThrows(IllegalArgumentException.class, () -> run(plan(step(Replacement.REPLACE, -1))));
			assertTrue(failure.getMessage().contains("nothing was changed"), failure.getMessage());
			assertEquals(1L, scalar("SELECT count(*) FROM " + schema + ".orders"));
			String undo = setup.contains("audit") ? "DROP TABLE %1$s.audit"
					: setup.contains("TRIGGER") ? "DROP TRIGGER t ON %1$s.orders"
							: setup.contains("RULE") ? "DROP RULE r ON %1$s.order_lines"
									: "ALTER TABLE %1$s.orders DROP CONSTRAINT back";
			sql(undo.formatted(schema));
		}
		assertTrue(run(plan(step(Replacement.REPLACE, -1))).isSuccess());
		assertEquals(2L, scalar("SELECT count(*) FROM " + schema + ".orders"));
	}

	@Test
	void stepTablesAreLockedWithTheModelOutputsBeforeAnyChange() throws Exception {
		var plan = plan(step(Replacement.REPLACE, -1));
		try (Connection holder = database.getConnection()) {
			holder.setAutoCommit(false);
			try (var statement = holder.prepareStatement("SELECT pg_advisory_xact_lock(?, ?)")) {
				statement.setInt(1, 0x53514C54);
				statement.setInt(2, lockKey(schema, "order_lines"));
				statement.execute();
			}
			var quick = new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.AUTO,
					Duration.ofMillis(200));
			try (var connection = database.getConnection()) {
				var failure = assertThrows(IllegalStateException.class, () -> MigrationModelRunner.run(connection,
						plan, new MigrationModelRunner.Options(false, List.of(), quick, null)));
				assertTrue(failure.getMessage().contains("order_lines"), failure.getMessage());
			}
			holder.rollback();
		}
		assertEquals(0L, scalar("SELECT count(*) FROM pg_class WHERE relname = 'summary' AND relnamespace = '"
				+ schema + "'::regnamespace"));
	}

	@Test
	void planRejectsAmbiguousWritersAndSelectsDownstream() throws Exception {
		var step = step(Replacement.REPLACE, -1);
		var models = plan(step).models();
		var twin = new MigrationTreeStep("twin", "1", List.of(), List.of(TableName.of(schema, "orders")),
				Replacement.APPEND, step.tables(), (s, c) -> {
				});
		assertThrows(IllegalArgumentException.class, () -> MigrationTransformPlan.of(models, List.of(step, twin)));
		var intoModel = new MigrationTreeStep("into_model", "1", List.of(), List.of(TableName.of(schema, "summary")),
				Replacement.APPEND, step.tables(), (s, c) -> {
				});
		assertThrows(IllegalArgumentException.class, () -> MigrationTransformPlan.of(models, List.of(intoModel)));
		assertThrows(IllegalArgumentException.class,
				() -> new MigrationTreeStep("x", "1", List.of(), List.of(TableName.of(schema, "orders")), null,
						step.tables(), (s, c) -> {
						}));
		var selected = plan(step).selectWithDownstream(Set.of("explode"));
		assertEquals(List.of("explode", "summary"),
				selected.stream().map(MigrationTransformPlan.Node::name).toList());
	}

	static int lockKey(String schema, String name) throws Exception {
		byte[] hash = MessageDigest.getInstance("SHA-256")
				.digest((schema + "\u0000" + name).getBytes(StandardCharsets.UTF_8));
		return ((hash[0] & 0xFF) << 24) | ((hash[1] & 0xFF) << 16) | ((hash[2] & 0xFF) << 8) | (hash[3] & 0xFF);
	}
}
