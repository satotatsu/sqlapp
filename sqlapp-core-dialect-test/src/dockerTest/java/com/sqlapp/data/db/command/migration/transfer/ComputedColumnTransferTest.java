/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * Computed (generated) columns between products: converted expressions,
 * unresolved expressions kept as copied values, and date differences.
 */
class ComputedColumnTransferTest {
	private static final MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));
	private static final MySQLContainer MYSQL = ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4"));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(SQL_SERVER);
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(MYSQL);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(SQL_SERVER);
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(MYSQL);
	}

	private static String id() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private static void sql(final DataSource source, final String... statements) throws Exception {
		try (Connection connection = source.getConnection(); var statement = connection.createStatement()) {
			for (final String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	private static DataSource sqlServer(final String database) {
		final var value = new com.microsoft.sqlserver.jdbc.SQLServerDataSource();
		value.setURL(SQL_SERVER.getJdbcUrl() + (database == null ? "" : ";databaseName=" + database));
		value.setUser(SQL_SERVER.getUsername());
		value.setPassword(SQL_SERVER.getPassword());
		return value;
	}

	private static DataSource postgres() throws Exception {
		final String database = "ck_" + id();
		try (var connection = POSTGRES.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var value = new org.postgresql.ds.PGSimpleDataSource();
		value.setURL(POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
		value.setUser(POSTGRES.getUsername());
		value.setPassword(POSTGRES.getPassword());
		return value;
	}

	private static DataSource mysql(final String database) throws Exception {
		try (var connection = java.sql.DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
				var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var value = new com.mysql.cj.jdbc.MysqlDataSource();
		value.setURL(MYSQL.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
		value.setUser("root");
		value.setPassword(MYSQL.getPassword());
		return value;
	}

	private TransferJobExecutionService.Review run(final DataSource source, final String sourceSchema,
			final DataSource target, final String targetSchema) throws Exception {
		final var job = Files.writeString(directory.resolve("t-" + id() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [items]\nsourceSchema: " + sourceSchema
						+ "\ntargetSchema: " + targetSchema + "\nschemaMode: CREATE_MISSING\n");
		final var bindings = Map.<String, DataSource>of("from", source, "to", target);
		final var service = new TransferJobExecutionService();
		final var review = service.review(job, bindings, directory);
		assertEquals(TransferJobExecutionService.Phase.COMPLETE, service.execute(review, bindings).phase());
		return review;
	}

	private static String ddl(final TransferJobExecutionService.Review review) {
		return String.join("\n",
				review.prepared().schemaPreparation().statements().stream().map(s -> s.sql()).toList());
	}

	private static List<String> warnings(final TransferJobExecutionService.Review review, final String code) {
		return review.prepared().warnings().stream().filter(w -> w.startsWith(code)).toList();
	}

	/** Copied rows and a new row read the same computed values on the target. */
	private static void computed(final DataSource target, final String insert, final String select,
			final String... expected) throws Exception {
		sql(target, insert);
		try (var connection = target.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(select)) {
			for (final String row : expected) {
				assertTrue(rows.next(), select);
				final var values = new java.util.ArrayList<String>();
				for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
					final Object value = rows.getObject(i);
					values.add(
							value instanceof java.math.BigDecimal decimal ? decimal.stripTrailingZeros().toPlainString()
									: String.valueOf(value));
				}
				assertEquals(row, String.join("|", values), select);
			}
		}
	}

	@Test
	void sqlServerComputedColumns() throws Exception {
		final String database = "CC_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource source = sqlServer(database);
		sql(source,
				"CREATE TABLE dbo.items (id int NOT NULL PRIMARY KEY, qty int, price decimal(10,2), code varchar(10),"
						+ " total AS (qty * price) PERSISTED, code_upper AS upper(code),"
						+ " label AS (code + '-' + CONVERT(varchar(10), qty)), numeric_code AS (isnumeric(code)))",
				"INSERT INTO dbo.items(id, qty, price, code) VALUES (1, 2, 3.50, 'ab')");
		final DataSource postgres = postgres();
		final var toPostgres = run(source, "dbo", postgres, "public");
		final String pgDdl = ddl(toPostgres);
		assertTrue(pgDdl.contains("CAST(qty AS VARCHAR(10))") && pgDdl.contains("UPPER(code)"), pgDdl);
		// isnumeric() has no translation: a regular column with the copied value.
		assertTrue(
				warnings(toPostgres, TransferSchemaChangeChecks.COMPUTED_UNRESOLVED).getFirst().contains("isnumeric()"),
				toPostgres.prepared().warnings().toString());
		// PostgreSQL 17 stores generated columns.
		assertEquals(2, warnings(toPostgres, TransferSchemaChangeChecks.COMPUTED_CONVERTED).stream()
				.filter(w -> w.contains("is STORED")).count(), toPostgres.prepared().warnings().toString());
		computed(postgres, "INSERT INTO items(id, qty, price, code) VALUES (2, 3, 1.25, 'cd')",
				"SELECT total, code_upper, label, numeric_code FROM items ORDER BY id", "7|AB|ab-2|0",
				"3.75|CD|cd-3|null");
		final String mysqlDatabase = "cc_" + id();
		final DataSource mysql = mysql(mysqlDatabase);
		final var toMysql = run(source, "dbo", mysql, mysqlDatabase);
		assertTrue(ddl(toMysql).contains("CAST(qty AS CHAR(10))"), ddl(toMysql));
		computed(mysql, "INSERT INTO items(id, qty, price, code) VALUES (2, 3, 1.25, 'cd')",
				"SELECT total, code_upper, label, numeric_code FROM items ORDER BY id", "7|AB|ab-2|0",
				"3.75|CD|cd-3|null");
	}

	@Test
	void postgresGeneratedColumns() throws Exception {
		final DataSource source = postgres();
		// amount: numeric without precision, which SQL Server and MySQL would round.
		sql(source,
				"CREATE TABLE items (id int NOT NULL PRIMARY KEY, qty int, price numeric(10,2), code varchar(10),"
						+ " amount numeric, total numeric GENERATED ALWAYS AS (qty * price) STORED,"
						+ " code_upper varchar(10) GENERATED ALWAYS AS (upper(code)) STORED)",
				"INSERT INTO items(id, qty, price, code, amount) VALUES (1, 2, 3.50, 'ab', 12345.6789)");
		final String database = "CC_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource sqlServer = sqlServer(database);
		final var toSqlServer = run(source, "public", sqlServer, "dbo");
		assertFalse(ddl(toSqlServer).contains("::"), ddl(toSqlServer));
		assertEquals(1, warnings(toSqlServer, TransferSchemaChangeChecks.NUMERIC_PRECISION).size(),
				toSqlServer.prepared().warnings().toString());
		computed(sqlServer, "INSERT INTO dbo.items(id, qty, price, code) VALUES (2, 3, 1.25, 'cd')",
				"SELECT total, code_upper, amount FROM dbo.items ORDER BY id", "7|AB|12345.6789", "3.75|CD|null");
		final String mysqlDatabase = "cc_" + id();
		final DataSource mysql = mysql(mysqlDatabase);
		final var toMysql = run(source, "public", mysql, mysqlDatabase);
		assertTrue(ddl(toMysql).contains("amount NUMERIC(65,30)"), ddl(toMysql));
		computed(mysql, "INSERT INTO items(id, qty, price, code) VALUES (2, 3, 1.25, 'cd')",
				"SELECT total, code_upper, amount FROM items ORDER BY id", "7|AB|12345.6789", "3.75|CD|null");
	}

	@Test
	void sqlServerDateDifferences() throws Exception {
		final String database = "CC_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource source = sqlServer(database);
		sql(source, "CREATE TABLE dbo.items (id int NOT NULL PRIMARY KEY, start_date date, end_date datetime2,"
				+ " days AS DATEDIFF(day, start_date, end_date), months AS DATEDIFF(month, start_date, end_date),"
				+ " years AS DATEDIFF(year, start_date, end_date),"
				+ " since int DEFAULT DATEDIFF(day, '2000-01-01', GETDATE()),"
				+ " CONSTRAINT ck_period CHECK (DATEDIFF(day, start_date, end_date) <= 400))",
				"INSERT INTO dbo.items(id, start_date, end_date) VALUES (1, '2024-01-31', '2024-03-01 23:59:00')");
		final DataSource postgres = postgres();
		final var toPostgres = run(source, "dbo", postgres, "public");
		assertTrue(warnings(toPostgres, TransferSchemaChangeChecks.COMPUTED_UNRESOLVED).isEmpty(),
				toPostgres.prepared().warnings().toString());
		// Day, month and year boundaries, ignoring the time of day.
		computed(postgres,
				"INSERT INTO items(id, start_date, end_date) VALUES (2, '2024-12-31', '2025-01-01 00:00:01')",
				"SELECT days, months, years, since > 9000 FROM items ORDER BY id", "30|2|0|true", "1|1|1|true");
		assertThrows(java.sql.SQLException.class, () -> sql(postgres,
				"INSERT INTO items(id, start_date, end_date) VALUES (3, '2024-01-01', '2026-01-01')"));
		final String mysqlDatabase = "cc_" + id();
		final DataSource mysql = mysql(mysqlDatabase);
		run(source, "dbo", mysql, mysqlDatabase);
		computed(mysql, "INSERT INTO items(id, start_date, end_date) VALUES (2, '2024-12-31', '2025-01-01 00:00:01')",
				"SELECT days, months, years, since > 9000 FROM items ORDER BY id", "30|2|0|1", "1|1|1|1");
		assertThrows(java.sql.SQLException.class,
				() -> sql(mysql, "INSERT INTO items(id, start_date, end_date) VALUES (3, '2024-01-01', '2026-01-01')"));
	}

	@Test
	void postgresDateSubtraction() throws Exception {
		final DataSource source = postgres();
		sql(source,
				"CREATE TABLE items (id int NOT NULL PRIMARY KEY, start_date date, end_date date,"
						+ " days int GENERATED ALWAYS AS (end_date - start_date) STORED,"
						+ " CONSTRAINT ck_period CHECK (end_date - start_date <= 400))",
				"INSERT INTO items(id, start_date, end_date) VALUES (1, '2024-01-31', '2024-03-01')");
		final String database = "CC_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource sqlServer = sqlServer(database);
		final var toSqlServer = run(source, "public", sqlServer, "dbo");
		assertTrue(ddl(toSqlServer).contains("DATEDIFF(day, start_date, end_date)"), ddl(toSqlServer));
		computed(sqlServer, "INSERT INTO dbo.items(id, start_date, end_date) VALUES (2, '2024-12-31', '2025-01-01')",
				"SELECT days FROM dbo.items ORDER BY id", "30", "1");
		assertThrows(java.sql.SQLException.class, () -> sql(sqlServer,
				"INSERT INTO dbo.items(id, start_date, end_date) VALUES (3, '2024-01-01', '2026-01-01')"));
	}

	@Test
	void sqlServerCaseExpressions() throws Exception {
		final String database = "CC_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource source = sqlServer(database);
		sql(source, "CREATE TABLE dbo.items (id int NOT NULL PRIMARY KEY, qty int, code varchar(10),"
				+ " tier AS (CASE WHEN qty > 10 THEN 'bulk' WHEN qty > 0 THEN 'some' ELSE 'none' END),"
				+ " amount AS IIF(qty > 5, 'many', 'few'), mixed AS (CASE WHEN qty > 0 THEN qty ELSE 'none' END),"
				+ " CONSTRAINT ck_code CHECK (CASE code WHEN 'x' THEN 1 ELSE 0 END = 0))",
				"INSERT INTO dbo.items(id, qty, code) VALUES (1, 12, 'a')");
		final DataSource postgres = postgres();
		final var toPostgres = run(source, "dbo", postgres, "public");
		// Results of different types: each product picks the type its own way.
		final var unresolved = warnings(toPostgres, TransferSchemaChangeChecks.COMPUTED_UNRESOLVED);
		assertEquals(1, unresolved.size(), unresolved.toString());
		assertTrue(unresolved.getFirst().contains("CASE with results of different types"), unresolved.toString());
		computed(postgres, "INSERT INTO items(id, qty, code) VALUES (2, 0, 'b')",
				"SELECT tier, amount FROM items ORDER BY id", "bulk|many", "none|few");
		assertThrows(java.sql.SQLException.class,
				() -> sql(postgres, "INSERT INTO items(id, qty, code) VALUES (3, 1, 'x')"));
		final String mysqlDatabase = "cc_" + id();
		final DataSource mysql = mysql(mysqlDatabase);
		run(source, "dbo", mysql, mysqlDatabase);
		computed(mysql, "INSERT INTO items(id, qty, code) VALUES (2, 0, 'b')",
				"SELECT tier, amount FROM items ORDER BY id", "bulk|many", "none|few");
		assertThrows(java.sql.SQLException.class,
				() -> sql(mysql, "INSERT INTO items(id, qty, code) VALUES (3, 1, 'x')"));
	}

	/**
	 * Views and triggers are not transferred; the review names those that use the
	 * tables.
	 */
	@Test
	void sourceViewsAndTriggersAreNamed() throws Exception {
		final String database = "CC_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource source = sqlServer(database);
		sql(source, "CREATE TABLE dbo.items (id int NOT NULL PRIMARY KEY, qty int, code varchar(10))",
				"CREATE TABLE dbo.others (id int NOT NULL PRIMARY KEY)", "CREATE TABLE dbo.audit (id int)",
				"CREATE VIEW dbo.big_items AS SELECT id, qty FROM dbo.items WHERE qty > 10",
				"CREATE VIEW dbo.big_item_count AS SELECT COUNT(*) AS n, SUM(b.qty) total FROM dbo.big_items b",
				"CREATE VIEW dbo.other_ids AS SELECT id FROM dbo.others",
				"CREATE VIEW dbo.item_codes AS SELECT ISNULL(i.code, 'none') AS code, size = CASE WHEN MAX(i.qty) > 10"
						+ " THEN 'big' ELSE 'small' END FROM dbo.items AS i GROUP BY ISNULL(i.code, 'none')",
				"CREATE VIEW dbo.item_pairs AS SELECT a.id, o.id AS other FROM dbo.items a JOIN dbo.others o ON o.id = a.id",
				"CREATE VIEW dbo.item_kinds AS SELECT id, 'big' AS kind FROM dbo.items WHERE qty > 10 UNION ALL"
						+ " SELECT id, 'small' FROM dbo.items WHERE qty <= 10",
				"CREATE VIEW dbo.common_items AS SELECT i.id FROM dbo.items i WHERE i.qty > (SELECT AVG(qty) FROM dbo.items)"
						+ " AND EXISTS (SELECT 1 FROM dbo.items j WHERE j.code = i.code AND j.id <> i.id)",
				"CREATE TRIGGER dbo.items_audit ON dbo.items AFTER INSERT AS INSERT INTO dbo.audit SELECT id FROM inserted",
				"CREATE PROCEDURE dbo.restock @id int AS BEGIN UPDATE dbo.items SET qty = qty + 10 WHERE id = @id;"
						+ " INSERT INTO dbo.audit VALUES (@id); END",
				"CREATE FUNCTION dbo.item_count() RETURNS int AS BEGIN RETURN (SELECT COUNT(*) FROM dbo.items) END",
				"CREATE PROCEDURE dbo.unrelated AS SELECT 1",
				"INSERT INTO dbo.items(id, qty, code) VALUES (1, 12, 'a'), (2, 3, NULL), (3, 20, 'a')");
		final DataSource postgres = postgres();
		final var review = run(source, "dbo", postgres, "public");
		final var named = warnings(review, "[SCHEMA_DEPENDENT_OBJECT]");
		assertEquals(10, named.size(), named.toString());
		// Procedures and functions that use the tables are named with what they write.
		final String routines = String.join("\n", named);
		assertTrue(routines.contains("Procedure restock uses transferred table items and is not transferred")
				&& routines.contains("writes items, audit (not transferred: audit)"), routines);
		assertTrue(routines.contains("Function item_count uses transferred table items"), routines);
		assertTrue(!routines.contains("unrelated"), routines);
		final String all = String.join("\n", named);
		assertTrue(all.contains("View big_items reads transferred table items"), all);
		assertTrue(all.contains("View big_item_count reads transferred table items"), all);
		assertTrue(all.contains("Trigger items_audit on table items"), all);
		// What a rewrite needs: when it fires, the tables it writes and SQL Server's
		// inserted rows.
		assertTrue(all.contains("It fires AFTER INSERT; once per statement; writes audit (not transferred: audit);"
				+ " it reads the inserted/deleted tables of SQL Server"), all);
		// A view joining a table that is not transferred cannot be proposed.
		assertTrue(all.contains("View item_pairs reads transferred table items")
				&& all.contains("not a transferred table"), all);
		// The proposed views are also a script in the prepared job directory.
		final String script = java.nio.file.Files
				.readString(review.prepared().directory().resolve("dependent-views.sql"));
		assertTrue(
				script.contains(
						"-- View item_pairs (reads items)\n-- Not converted: dbo.others (not a transferred table)"),
				script);
		assertTrue(script.contains("\nCREATE VIEW big_items AS SELECT id, qty FROM items WHERE qty > 10;\n"), script);
		// The proposed views work on the target: run the script.
		for (final String statement : script.split(";\n"))
			if (statement.contains("CREATE VIEW "))
				sql(postgres, statement.substring(statement.indexOf("CREATE VIEW ")));
		try (var connection = postgres.getConnection(); var statement = connection.createStatement()) {
			assertEquals("2|32", one(statement, "SELECT n || '|' || total FROM big_item_count"));
			assertEquals("a:big,none:small",
					one(statement, "SELECT string_agg(code || ':' || size, ',' ORDER BY code) FROM item_codes"));
			// UNION ALL, a scalar subquery and a correlated EXISTS.
			assertEquals("1:big,2:small,3:big",
					one(statement, "SELECT string_agg(id || ':' || kind, ',' ORDER BY id) FROM item_kinds"));
			assertEquals("1,3", one(statement, "SELECT string_agg(id::text, ',' ORDER BY id) FROM common_items"));
		}
	}

	/** Runs each proposed CREATE VIEW, in the order of the review. */
	private static void createProposedViews(final List<String> warnings, final DataSource target) throws Exception {
		for (final String warning : warnings) {
			final int at = warning.indexOf("CREATE VIEW ");
			if (at >= 0) {
				final String create = warning.substring(at);
				sql(target, create.substring(0, create.indexOf(". ") < 0 ? create.length() - 1 : create.indexOf(". ")));
			}
		}
	}

	private static String one(final java.sql.Statement statement, final String query) throws Exception {
		try (var rows = statement.executeQuery(query)) {
			assertTrue(rows.next(), query);
			return rows.getString(1);
		}
	}

	@Test
	void postgresAndMysqlViewsAndTriggersAreNamed() throws Exception {
		final DataSource source = postgres();
		sql(source, "CREATE TABLE items (id int NOT NULL PRIMARY KEY, qty int, code varchar(10))",
				"CREATE VIEW big_items AS SELECT id, COALESCE(code, 'none') AS code FROM items WHERE qty > 10",
				"CREATE VIEW item_sizes AS SELECT CASE WHEN i.qty > 10 THEN 'big' ELSE 'small' END AS size,"
						+ " COUNT(*) AS n FROM items i GROUP BY CASE WHEN i.qty > 10 THEN 'big' ELSE 'small' END",
				"CREATE VIEW item_kinds AS SELECT id, 'big'::text AS kind FROM items WHERE qty > 10 UNION ALL"
						+ " SELECT id, 'small' FROM items WHERE qty <= 10",
				"CREATE VIEW above_average AS SELECT i.id FROM items i WHERE i.qty > (SELECT avg(qty) FROM items)"
						+ " AND NOT EXISTS (SELECT 1 FROM items j WHERE j.code = i.code AND j.id <> i.id)",
				"CREATE FUNCTION touch() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NEW; END $$",
				"CREATE FUNCTION restock_all() RETURNS void LANGUAGE plpgsql AS $$ BEGIN UPDATE items SET qty = qty + 1; END $$",
				"CREATE TRIGGER items_touch BEFORE INSERT ON items FOR EACH ROW EXECUTE FUNCTION touch()",
				"INSERT INTO items(id, qty, code) VALUES (1, 12, NULL), (2, 3, 'b'), (3, 20, 'c')");
		final String database = "cc_" + id();
		final DataSource mysql = mysql(database);
		final var fromPostgres = warnings(run(source, "public", mysql, database), "[SCHEMA_DEPENDENT_OBJECT]");
		assertEquals(7, fromPostgres.size(), fromPostgres.toString());
		final String all = String.join("\n", fromPostgres);
		assertTrue(all.contains("View big_items reads transferred table items"), all);
		assertTrue(all.contains("Trigger items_touch on table items"), all);
		assertTrue(all.contains("It fires BEFORE INSERT; for each row; its body is in function touch()."), all);
		assertTrue(all.contains("Function restock_all uses transferred table items")
				&& all.contains("is written in plpgsql"), all);
		assertEquals(4, all.split("CREATE VIEW ").length - 1, all);
		createProposedViews(fromPostgres, mysql);
		try (var connection = mysql.getConnection(); var statement = connection.createStatement()) {
			assertEquals("none,c", one(statement, "SELECT GROUP_CONCAT(code ORDER BY id) FROM big_items"));
			assertEquals("big:2,small:1",
					one(statement, "SELECT GROUP_CONCAT(CONCAT(size, ':', n) ORDER BY size) FROM item_sizes"));
			assertEquals("1:big,2:small,3:big",
					one(statement, "SELECT GROUP_CONCAT(CONCAT(id, ':', kind) ORDER BY id) FROM item_kinds"));
			assertEquals("1,3", one(statement, "SELECT GROUP_CONCAT(id ORDER BY id) FROM above_average"));
		}
		sql(mysql, "CREATE TRIGGER items_touch BEFORE INSERT ON items FOR EACH ROW SET NEW.qty = NEW.qty");
		final DataSource postgresTarget = postgres();
		final var fromMysql = warnings(run(mysql, database, postgresTarget, "public"), "[SCHEMA_DEPENDENT_OBJECT]");
		assertEquals(6, fromMysql.size(), fromMysql.toString());
		assertEquals(4, String.join("\n", fromMysql).split("CREATE VIEW ").length - 1, fromMysql.toString());
		createProposedViews(fromMysql, postgresTarget);
		try (var connection = postgresTarget.getConnection(); var statement = connection.createStatement()) {
			assertEquals("none,c", one(statement, "SELECT string_agg(code, ',' ORDER BY code DESC) FROM big_items"));
			assertEquals("2", one(statement, "SELECT n FROM item_sizes WHERE size = 'big'"));
			assertEquals("1:big,2:small,3:big",
					one(statement, "SELECT string_agg(id || ':' || kind, ',' ORDER BY id) FROM item_kinds"));
			assertEquals("1,3", one(statement, "SELECT string_agg(id::text, ',' ORDER BY id) FROM above_average"));
		}
	}
}
