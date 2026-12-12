/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.command.GenerateDiffSqlCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.Schema;

/**
 * A trigger, view, function or procedure whose definition changed: the diff SQL
 * replaces it, where it produced no SQL before and the target kept the old
 * definition. Each object is read from the database in its old and new form,
 * the old form is restored, and the generated SQL is run.
 */
class ChangedDefinitionTest {
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));
	private static final MySQLContainer MYSQL = ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4"));
	private static final MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(MYSQL);
		ReusableTestcontainers.start(SQL_SERVER);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(MYSQL);
		ReusableTestcontainers.stop(SQL_SERVER);
	}

	private static void execute(final Connection connection, final List<String> sqls) throws SQLException {
		try (var statement = connection.createStatement()) {
			for (final String sql : sqls) {
				statement.execute(sql);
			}
		}
	}

	private static String value(final Connection connection, final String query) throws SQLException {
		try (var statement = connection.createStatement(); var result = statement.executeQuery(query)) {
			assertTrue(result.next(), query);
			return result.getString(1);
		}
	}

	/** The objects of the schema, read with their definitions. */
	private static Schema read(final Connection connection, final Dialect dialect, final String name) {
		final var reader = dialect.getCatalogReader().getSchemaReader();
		final var schema = new Schema(name);
		schema.setDialect(dialect);
		final var views = reader.getViewReader();
		views.setSchemaName(name);
		schema.getViews().addAll(views.getAllFull(connection));
		final var triggers = reader.getTriggerReader();
		triggers.setSchemaName(name);
		schema.getTriggers().addAll(triggers.getAll(connection));
		final var functions = reader.getFunctionReader();
		functions.setSchemaName(name);
		schema.getFunctions().addAll(functions.getAllFull(connection));
		final var procedures = reader.getProcedureReader();
		if (procedures != null) {
			procedures.setSchemaName(name);
			schema.getProcedures().addAll(procedures.getAllFull(connection));
		}
		return schema;
	}

	/**
	 * Creates the old objects, reads them, replaces them with the new ones, reads
	 * those, restores the old ones and runs the diff SQL for each kind.
	 *
	 * @return the generated SQL
	 */
	private static List<String> replace(final Connection connection, final String schemaName,
			final List<String> setup, final List<String> before, final List<String> drop, final List<String> after,
			final List<String> kinds) throws SQLException {
		execute(connection, setup);
		execute(connection, before);
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final Schema original = read(connection, dialect, schemaName);
		execute(connection, drop);
		execute(connection, after);
		final Schema target = read(connection, dialect, schemaName);
		execute(connection, drop);
		execute(connection, before);
		final var generated = new ArrayList<String>();
		for (final String kind : kinds) {
			final var command = new GenerateDiffSqlCommand();
			switch (kind) {
			case "views" -> {
				command.setOriginal(original.getViews());
				command.setTarget(target.getViews());
			}
			case "triggers" -> {
				command.setOriginal(original.getTriggers());
				command.setTarget(target.getTriggers());
			}
			case "functions" -> {
				command.setOriginal(original.getFunctions());
				command.setTarget(target.getFunctions());
			}
			default -> {
				command.setOriginal(original.getProcedures());
				command.setTarget(target.getProcedures());
			}
			}
			command.setSqlFactoryRegistry(dialect.createSqlFactoryRegistry());
			command.run();
			assertFalse(command.getSqlOperations().isEmpty(), kind + " produced no SQL");
			command.getSqlOperations().forEach(operation -> generated.add(operation.getSqlText()));
		}
		for (final String sql : generated) {
			try {
				execute(connection, List.of(sql));
			} catch (final SQLException failure) {
				throw new AssertionError("Generated SQL failed on " + dialect.getProductName() + ":\n" + sql.replace("\r", "<CR>")
						+ "\n\nAll:\n" + String.join("\n;\n", generated), failure);
			}
		}
		return generated;
	}

	@Test
	void sqlServer() throws Exception {
		try (Connection connection = SQL_SERVER.createConnection("")) {
			final var generated = replace(connection, "dbo",
					List.of("CREATE TABLE dbo.cd_items (id int)", "CREATE TABLE dbo.cd_audit (v int)"),
					List.of("CREATE VIEW dbo.cd_view AS SELECT 1 AS x",
							"CREATE TRIGGER dbo.cd_trigger ON dbo.cd_items AFTER INSERT AS INSERT INTO dbo.cd_audit VALUES (1)",
							"CREATE FUNCTION dbo.cd_function() RETURNS int AS BEGIN RETURN 1 END",
							"CREATE PROCEDURE dbo.cd_procedure AS SELECT 1 AS x"),
					List.of("DROP VIEW dbo.cd_view", "DROP TRIGGER dbo.cd_trigger", "DROP FUNCTION dbo.cd_function",
							"DROP PROCEDURE dbo.cd_procedure"),
					List.of("CREATE VIEW dbo.cd_view AS SELECT 2 AS x",
							"CREATE TRIGGER dbo.cd_trigger ON dbo.cd_items AFTER INSERT AS INSERT INTO dbo.cd_audit VALUES (2)",
							"CREATE FUNCTION dbo.cd_function() RETURNS int AS BEGIN RETURN 2 END",
							"CREATE PROCEDURE dbo.cd_procedure AS SELECT 2 AS x"),
					List.of("views", "triggers", "functions", "procedures"));
			// SQL Server 2016 SP1 and later: CREATE OR ALTER, no DROP.
			assertTrue(generated.stream().noneMatch(sql -> sql.toUpperCase(Locale.ROOT).startsWith("DROP")),
					String.join("\n;\n", generated));
			assertEquals("2", value(connection, "SELECT x FROM dbo.cd_view"));
			assertEquals("2", value(connection, "SELECT dbo.cd_function()"));
			assertEquals("2", value(connection, "EXEC dbo.cd_procedure"));
			execute(connection, List.of("INSERT INTO dbo.cd_items VALUES (1)"));
			assertEquals("2", value(connection, "SELECT MAX(v) FROM dbo.cd_audit"));
		}
	}

	@Test
	void mysql() throws Exception {
		// As root: routines and triggers with binary logging need SUPER on MySQL.
		try (Connection connection = java.sql.DriverManager.getConnection(MYSQL.getJdbcUrl(), "root",
				MYSQL.getPassword())) {
			final String schema = connection.getCatalog();
			replace(connection, schema,
					List.of("CREATE TABLE cd_items (id int)", "CREATE TABLE cd_audit (v int)"),
					List.of("CREATE VIEW cd_view AS SELECT 1 AS x",
							"CREATE TRIGGER cd_trigger AFTER INSERT ON cd_items FOR EACH ROW INSERT INTO cd_audit VALUES (1)",
							"CREATE FUNCTION cd_function() RETURNS int DETERMINISTIC NO SQL RETURN 1",
							"CREATE PROCEDURE cd_procedure() SELECT 1 AS x"),
					List.of("DROP VIEW cd_view", "DROP TRIGGER cd_trigger", "DROP FUNCTION cd_function",
							"DROP PROCEDURE cd_procedure"),
					List.of("CREATE VIEW cd_view AS SELECT 2 AS x",
							"CREATE TRIGGER cd_trigger AFTER INSERT ON cd_items FOR EACH ROW INSERT INTO cd_audit VALUES (2)",
							"CREATE FUNCTION cd_function() RETURNS int DETERMINISTIC NO SQL RETURN 2",
							"CREATE PROCEDURE cd_procedure() SELECT 2 AS x"),
					List.of("views", "triggers", "functions", "procedures"));
			assertEquals("2", value(connection, "SELECT x FROM cd_view"));
			assertEquals("2", value(connection, "SELECT cd_function()"));
			assertEquals("2", value(connection, "CALL cd_procedure()"));
			execute(connection, List.of("INSERT INTO cd_items VALUES (1)"));
			assertEquals("2", value(connection, "SELECT MAX(v) FROM cd_audit"));
		}
	}

	@Test
	void postgres() throws Exception {
		try (Connection connection = POSTGRES.createConnection("")) {
			replace(connection, "public",
					List.of("CREATE TABLE cd_items (id int)", "CREATE TABLE cd_audit (v int)",
							"CREATE FUNCTION cd_audit1() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
									+ " INSERT INTO cd_audit VALUES (1); RETURN NEW; END $$",
							"CREATE FUNCTION cd_audit2() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
									+ " INSERT INTO cd_audit VALUES (2); RETURN NEW; END $$"),
					List.of("CREATE VIEW cd_view AS SELECT 1 AS x",
							"CREATE TRIGGER cd_trigger AFTER INSERT ON cd_items FOR EACH ROW EXECUTE FUNCTION cd_audit1()"),
					List.of("DROP VIEW cd_view", "DROP TRIGGER cd_trigger ON cd_items"),
					List.of("CREATE VIEW cd_view AS SELECT 2 AS x",
							"CREATE TRIGGER cd_trigger AFTER INSERT ON cd_items FOR EACH ROW EXECUTE FUNCTION cd_audit2()"),
					List.of("views", "triggers"));
			assertEquals("2", value(connection, "SELECT x FROM cd_view"));
			execute(connection, List.of("INSERT INTO cd_items VALUES (1)"));
			assertEquals("2", value(connection, "SELECT MAX(v) FROM cd_audit"));
		}
	}
}
