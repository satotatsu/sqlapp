/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Trigger;

/**
 * Triggers read from each product, dropped, created again from the SQL sqlapp
 * generates, and run: row and statement triggers, BEFORE/AFTER/INSTEAD OF,
 * INSERT, UPDATE and DELETE, bodies of several statements and WHEN conditions.
 * Comparing generated text with expected text misses SQL the product rejects;
 * running it does not.
 */
class TriggerRoundTripTest {
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));
	private static final MySQLContainer MYSQL = ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4"));
	private static final MariaDBContainer MARIADB = ReusableTestcontainers
			.configure(new MariaDBContainer("mariadb:11.8"));
	private static final MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());
	private static final OracleContainer ORACLE = ReusableTestcontainers.configure(
			new OracleContainer(System.getProperty("sqlapp.test.oracle.image", "gvenzl/oracle-free:23-slim-faststart"))
					.withStartupTimeout(java.time.Duration.ofMinutes(10)));

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(MYSQL);
		ReusableTestcontainers.start(MARIADB);
		ReusableTestcontainers.start(SQL_SERVER);
		ReusableTestcontainers.start(ORACLE);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(MYSQL);
		ReusableTestcontainers.stop(MARIADB);
		ReusableTestcontainers.stop(SQL_SERVER);
		ReusableTestcontainers.stop(ORACLE);
	}

	private static void execute(final Connection connection, final String... sqls) throws SQLException {
		try (var statement = connection.createStatement()) {
			for (final String sql : sqls) {
				statement.execute(sql);
			}
		}
	}

	private static List<String> rows(final Connection connection, final String query) throws SQLException {
		final var rows = new ArrayList<String>();
		try (var statement = connection.createStatement(); var result = statement.executeQuery(query)) {
			final int count = result.getMetaData().getColumnCount();
			while (result.next()) {
				final var row = new ArrayList<String>();
				for (int i = 1; i <= count; i++) {
					row.add(result.getString(i));
				}
				rows.add(String.join("|", row));
			}
		}
		return rows;
	}

	/**
	 * Reads the triggers, drops them, creates them from the generated SQL and
	 * checks each was created again.
	 *
	 * @param drop DROP TRIGGER for a trigger
	 */
	private static void recreate(final Connection connection, final String schema, final List<String> names,
			final Function<Trigger, String> drop) throws SQLException {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final var reader = dialect.getCatalogReader().getSchemaReader().getTriggerReader();
		final var triggers = new ArrayList<Trigger>();
		for (final String name : names) {
			reader.setSchemaName(schema);
			reader.setObjectName(name);
			final var read = reader.getAll(connection);
			assertEquals(1, read.size(), name + " " + read);
			triggers.add(read.getFirst());
		}
		final var generated = new ArrayList<String>();
		for (final Trigger trigger : triggers) {
			final SqlFactory<Trigger> factory = dialect.createSqlFactoryRegistry().getSqlFactory(trigger,
					SqlType.CREATE);
			factory.createSql(trigger).forEach(operation -> generated.add(operation.getSqlText()));
		}
		for (final Trigger trigger : triggers) {
			execute(connection, drop.apply(trigger));
		}
		for (final String sql : generated) {
			try {
				execute(connection, sql);
			} catch (final SQLException failure) {
				throw new AssertionError("Generated trigger SQL failed on " + dialect.getProductName() + ":\n" + sql,
						failure);
			}
		}
		for (final String name : names) {
			reader.setSchemaName(schema);
			reader.setObjectName(name);
			assertFalse(reader.getAll(connection).isEmpty(), name + " was not created again:\n" + generated);
		}
	}

	@Test
	void postgres() throws Exception {
		try (Connection connection = POSTGRES.createConnection("")) {
			execute(connection, "CREATE TABLE tr_items (id int PRIMARY KEY, qty int, note varchar(20))",
					"CREATE TABLE tr_audit (op varchar(10), id int)",
					"CREATE FUNCTION tr_audit_row() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
							+ " INSERT INTO tr_audit VALUES (TG_OP, COALESCE(NEW.id, OLD.id)); RETURN NEW; END $$",
					"CREATE FUNCTION tr_audit_statement() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
							+ " INSERT INTO tr_audit VALUES ('STATEMENT', 0); RETURN NULL; END $$",
					"CREATE FUNCTION tr_note() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
							+ " NEW.note := 'qty changed'; RETURN NEW; END $$",
					"CREATE TRIGGER tr_row AFTER INSERT OR UPDATE ON tr_items FOR EACH ROW EXECUTE FUNCTION tr_audit_row()",
					"CREATE TRIGGER tr_statement AFTER DELETE ON tr_items FOR EACH STATEMENT"
							+ " EXECUTE FUNCTION tr_audit_statement()",
					"CREATE TRIGGER tr_when BEFORE UPDATE OF qty ON tr_items FOR EACH ROW"
							+ " WHEN (OLD.qty IS DISTINCT FROM NEW.qty) EXECUTE FUNCTION tr_note()");
			recreate(connection, "public", List.of("tr_row", "tr_statement", "tr_when"),
					trigger -> "DROP TRIGGER " + trigger.getName() + " ON " + trigger.getTableName());
			execute(connection, "INSERT INTO tr_items VALUES (1, 1, NULL), (2, 2, NULL)",
					"UPDATE tr_items SET qty = 5 WHERE id = 1", "UPDATE tr_items SET note = 'x' WHERE id = 2");
			// The WHEN condition: only the row whose qty changed is noted.
			assertEquals(List.of("1|qty changed", "2|x"),
					rows(connection, "SELECT id, note FROM tr_items ORDER BY id"));
			execute(connection, "DELETE FROM tr_items");
			assertEquals(List.of("INSERT|1", "INSERT|2", "STATEMENT|0", "UPDATE|1", "UPDATE|2"),
					rows(connection, "SELECT op, id FROM tr_audit ORDER BY op <> 'INSERT', op, id"));
		}
	}

	private static void mysqlFamily(final JdbcDatabaseContainer<?> container) throws Exception {
		// As root: creating triggers with binary logging needs SUPER on MySQL.
		try (Connection connection = java.sql.DriverManager.getConnection(container.getJdbcUrl(), "root",
				container.getPassword())) {
			final String schema = connection.getCatalog();
			execute(connection, "CREATE TABLE tr_items (id int PRIMARY KEY, qty int, note varchar(20))",
					"CREATE TABLE tr_audit (op varchar(10), id int)",
					"CREATE TRIGGER tr_before BEFORE INSERT ON tr_items FOR EACH ROW SET NEW.qty = COALESCE(NEW.qty, 0)",
					"CREATE TRIGGER tr_update AFTER UPDATE ON tr_items FOR EACH ROW BEGIN"
							+ " IF NEW.qty <> OLD.qty THEN INSERT INTO tr_audit VALUES ('UPDATE', NEW.id); END IF;"
							+ " INSERT INTO tr_audit VALUES ('ANY', NEW.id); END",
					"CREATE TRIGGER tr_delete AFTER DELETE ON tr_items FOR EACH ROW"
							+ " INSERT INTO tr_audit VALUES ('DELETE', OLD.id)");
			recreate(connection, schema, List.of("tr_before", "tr_update", "tr_delete"),
					trigger -> "DROP TRIGGER " + trigger.getName());
			execute(connection, "INSERT INTO tr_items(id) VALUES (1), (2)", "UPDATE tr_items SET qty = 3 WHERE id = 1",
					"UPDATE tr_items SET note = 'x' WHERE id = 2", "DELETE FROM tr_items WHERE id = 2");
			assertEquals(List.of("ANY|1", "ANY|2", "DELETE|2", "UPDATE|1"),
					rows(connection, "SELECT op, id FROM tr_audit ORDER BY op, id"));
		}
	}

	@Test
	void mysql() throws Exception {
		mysqlFamily(MYSQL);
	}

	@Test
	void mariadb() throws Exception {
		mysqlFamily(MARIADB);
	}

	@Test
	void sqlServer() throws Exception {
		try (Connection connection = SQL_SERVER.createConnection("")) {
			execute(connection, "CREATE TABLE dbo.tr_items (id int PRIMARY KEY, qty int)",
					"CREATE TABLE dbo.tr_audit (op varchar(10), id int)",
					"CREATE VIEW dbo.tr_items_view AS SELECT id, qty FROM dbo.tr_items",
					"CREATE TRIGGER dbo.tr_change ON dbo.tr_items AFTER UPDATE, DELETE AS BEGIN"
							+ " SET NOCOUNT ON; INSERT INTO dbo.tr_audit SELECT 'OLD', id FROM deleted;"
							+ " INSERT INTO dbo.tr_audit SELECT 'NEW', id FROM inserted; END",
					"CREATE TRIGGER dbo.tr_instead ON dbo.tr_items_view INSTEAD OF INSERT AS"
							+ " INSERT INTO dbo.tr_items SELECT id, qty * 10 FROM inserted");
			recreate(connection, "dbo", List.of("tr_change", "tr_instead"),
					trigger -> "DROP TRIGGER dbo." + trigger.getName());
			execute(connection, "INSERT INTO dbo.tr_items_view VALUES (1, 1), (2, 2)",
					"UPDATE dbo.tr_items SET qty = qty + 1", "DELETE FROM dbo.tr_items WHERE id = 2");
			assertEquals(List.of("1|11", "NEW|1", "NEW|2", "OLD|1", "OLD|2", "OLD|2"),
					rows(connection,
							"SELECT CAST(id AS varchar) + '|' + CAST(qty AS varchar) FROM dbo.tr_items UNION ALL"
									+ " SELECT op + '|' + CAST(id AS varchar) FROM dbo.tr_audit ORDER BY 1"));
		}
	}

	@Test
	void oracle() throws Exception {
		try (Connection connection = ORACLE.createConnection("")) {
			final String schema = connection.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			execute(connection, "CREATE TABLE TR_ITEMS (ID NUMBER(10) PRIMARY KEY, QTY NUMBER(10))",
					"CREATE TABLE TR_AUDIT (OP VARCHAR2(10), ID NUMBER(10))",
					"CREATE TRIGGER TR_ROW BEFORE INSERT OR UPDATE ON TR_ITEMS FOR EACH ROW"
							+ " WHEN (NEW.QTY IS NULL) BEGIN :NEW.QTY := 0; END;",
					"CREATE TRIGGER TR_STATEMENT AFTER DELETE ON TR_ITEMS BEGIN"
							+ " INSERT INTO TR_AUDIT VALUES ('DELETE', 0); END;",
					"CREATE TRIGGER TR_AUDIT_ROW AFTER UPDATE ON TR_ITEMS FOR EACH ROW BEGIN"
							+ " INSERT INTO TR_AUDIT VALUES ('UPDATE', :NEW.ID); END;");
			recreate(connection, schema, List.of("TR_ROW", "TR_STATEMENT", "TR_AUDIT_ROW"),
					trigger -> "DROP TRIGGER " + trigger.getName());
			try (var statement = connection.createStatement()) {
				statement.execute("INSERT INTO TR_ITEMS(ID) VALUES (1)");
				statement.execute("INSERT INTO TR_ITEMS(ID) VALUES (2)");
				statement.execute("UPDATE TR_ITEMS SET QTY = 3");
				statement.execute("DELETE FROM TR_ITEMS");
			}
			assertEquals(List.of("DELETE|0", "UPDATE|1", "UPDATE|2"),
					rows(connection, "SELECT OP, ID FROM TR_AUDIT ORDER BY OP, ID"));
		}
	}
}
