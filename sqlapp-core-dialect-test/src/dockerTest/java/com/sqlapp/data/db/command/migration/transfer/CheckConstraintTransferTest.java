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
 * CHECK constraints between products: converted, enforced, and stable under
 * APPLY_DIFFERENCES.
 */
class CheckConstraintTransferTest {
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

	private TransferJobExecutionService.Review review(final DataSource source, final String sourceSchema,
			final DataSource target, final String targetSchema, final String mode) throws Exception {
		final var job = Files.writeString(directory.resolve("t-" + id() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [items]\nsourceSchema: " + sourceSchema
						+ "\ntargetSchema: " + targetSchema + "\nschemaMode: " + mode + "\n"
						+ ("APPLY_DIFFERENCES".equals(mode) ? "dataMode: SCHEMA_ONLY\n" : ""));
		return new TransferJobExecutionService().review(job, Map.of("from", source, "to", target), directory);
	}

	private static String sql(final TransferJobExecutionService.Review review) {
		return String.join("\n",
				review.prepared().schemaPreparation().statements().stream().map(s -> s.sql()).toList());
	}

	private static List<String> warnings(final TransferJobExecutionService.Review review, final String code) {
		return review.prepared().warnings().stream().filter(w -> w.startsWith(code)).toList();
	}

	private static void execute(final TransferJobExecutionService.Review review, final DataSource source,
			final DataSource target) throws Exception {
		assertEquals(TransferJobExecutionService.Phase.COMPLETE,
				new TransferJobExecutionService().execute(review, Map.of("from", source, "to", target)).phase());
	}

	/** The target rejects a row that breaks the CHECK. */
	private static void rejects(final DataSource target, final String insert) {
		assertThrows(java.sql.SQLException.class, () -> sql(target, insert), insert);
	}

	private static final String COLUMNS = "(id int NOT NULL PRIMARY KEY, qty int CHECK (qty > 0),"
			+ " status char(1) CONSTRAINT ck_status CHECK (status IN ('A','B')), code varchar(10) CHECK (%s(code) = 3),"
			+ " lo int, hi int, CONSTRAINT ck_range CHECK (lo <= hi AND hi BETWEEN 0 AND 100),"
			+ " name varchar(20) CHECK (name LIKE 'N%%' OR name IS NULL)%s)";

	@Test
	void sqlServerChecksOnPostgresAndMysql() throws Exception {
		final String database = "CK_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource source = sqlServer(database);
		sql(source,
				"CREATE TABLE dbo.items " + String.format(COLUMNS, "len",
						", ref varchar(10) COLLATE Japanese_CI_AS CONSTRAINT ck_ref CHECK (isnumeric(ref) = 1)"),
				"INSERT INTO dbo.items VALUES (1, 5, 'A', 'abc', 1, 2, 'Nx', '12')");
		final DataSource postgres = postgres();
		final String mysqlDatabase = "ck_" + id();
		final DataSource mysql = mysql(mysqlDatabase);
		for (final var target : List.of(postgres, mysql)) {
			final var review = review(source, "dbo", target, target == postgres ? "public" : mysqlDatabase,
					"CREATE_MISSING");
			final String ddl = sql(review);
			assertTrue(ddl.contains("(code) = (3)") && !ddl.contains("len("), ddl);
			assertFalse(ddl.contains("ck_ref") || ddl.contains("isnumeric"), ddl);
			// SQL Server collations are not written for another product; the column
			// with its own collation is named.
			assertFalse(ddl.toUpperCase(java.util.Locale.ROOT).contains("COLLATE"), ddl);
			final var collations = warnings(review, TransferSchemaChangeChecks.COLLATION);
			assertEquals(1, collations.size(), review.prepared().warnings().toString());
			assertTrue(collations.getFirst().contains("items.ref (Japanese_CI_AS)"), collations.getFirst());
			final var unresolved = warnings(review, TransferSchemaChangeChecks.CHECK_UNRESOLVED);
			assertEquals(1, unresolved.size(), review.prepared().warnings().toString());
			assertTrue(unresolved.getFirst().contains("isnumeric()"), unresolved.getFirst());
			assertTrue(warnings(review, TransferSchemaChangeChecks.CHECK_CONVERTED).stream()
					.anyMatch(w -> w.contains("trailing spaces")), review.prepared().warnings().toString());
			execute(review, source, target);
			rejects(target, "INSERT INTO items(id, qty) VALUES (2, 0)");
			rejects(target, "INSERT INTO items(id, status) VALUES (3, 'C')");
			rejects(target, "INSERT INTO items(id, code) VALUES (4, 'abcd')");
			rejects(target, "INSERT INTO items(id, lo, hi) VALUES (5, 3, 2)");
			rejects(target, "INSERT INTO items(id, lo, hi) VALUES (6, 1, 101)");
			rejects(target, "INSERT INTO items(id, name) VALUES (7, 'x')");
			sql(target,
					"INSERT INTO items(id, qty, status, code, lo, hi, name) VALUES (8, 1, 'B', 'xyz', 0, 100, NULL)");
		}
	}

	/**
	 * PostgreSQL stores IN as = ANY (ARRAY[...]) and LIKE as ~~ with casts; SQL
	 * Server gets plain SQL, and a second review against the created table plans no
	 * CHECK change.
	 */
	@Test
	void postgresChecksOnSqlServer() throws Exception {
		final DataSource source = postgres();
		sql(source, "CREATE TABLE items " + String.format(COLUMNS, "length", ""),
				"INSERT INTO items VALUES (1, 5, 'A', 'abc', 1, 2, 'Nx')");
		final String database = "CK_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource target = sqlServer(database);
		final var review = review(source, "public", target, "dbo", "CREATE_MISSING");
		final String ddl = sql(review);
		assertTrue(ddl.contains("status IN ('A', 'B')") && ddl.contains("LEN(") && !ddl.contains("::")
				&& !ddl.contains("~~") && !ddl.contains("ANY"), ddl);
		execute(review, source, target);
		rejects(target, "INSERT INTO dbo.items(id, status) VALUES (3, 'C')");
		rejects(target, "INSERT INTO dbo.items(id, name) VALUES (7, 'x')");
		final var again = review(source, "public", target, "dbo", "APPLY_DIFFERENCES");
		final String changes = sql(again).toLowerCase(java.util.Locale.ROOT);
		assertFalse(changes.contains("check") || changes.contains("drop constraint"), changes);
	}

	/**
	 * A mapping file renames columns: CHECK conditions and filtered-index
	 * predicates use the new names, then convert for PostgreSQL.
	 */
	@Test
	void mappedColumnsBetweenProducts() throws Exception {
		final String database = "CK_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource source = sqlServer(database);
		sql(source,
				"CREATE TABLE dbo.items (id int NOT NULL PRIMARY KEY, qty int, code varchar(10),"
						+ " CONSTRAINT ck_qty CHECK (qty > 0 AND len(code) = 3))",
				"CREATE INDEX ix_items_qty ON dbo.items(qty) WHERE qty > 10",
				"CREATE UNIQUE INDEX ux_items_code ON dbo.items(code) WHERE code IS NOT NULL",
				"CREATE INDEX ix_items_odd ON dbo.items(code) WHERE code IS NOT NULL AND qty <> 7",
				"INSERT INTO dbo.items VALUES (1, 5, 'abc')");
		Files.writeString(directory.resolve("mapping.yaml"),
				"formatVersion: 1\ntables:\n  items:\n    columns:\n      qty: {name: quantity}\n      code: {name: item_code}\n");
		final DataSource target = postgres();
		final var job = Files.writeString(directory.resolve("t-" + id() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [items]\nsourceSchema: dbo\ntargetSchema: public\n"
						+ "schemaMode: CREATE_MISSING\nmappingFile: mapping.yaml\n");
		final var review = new TransferJobExecutionService().review(job, Map.of("from", source, "to", target),
				directory);
		final String ddl = sql(review);
		assertTrue(ddl.contains("quantity > (0)") && ddl.contains("LENGTH(item_code)"), ddl);
		assertTrue(ddl.contains("WHERE quantity > (10)")
				&& ddl.contains("WHERE item_code IS NOT NULL AND quantity <> (7)"), ddl);
		assertTrue(ddl.contains("ux_items_code") && ddl.contains("WHERE item_code IS NOT NULL"), ddl);
		execute(review, source, target);
		rejects(target, "INSERT INTO items(id, quantity, item_code) VALUES (2, 0, 'abc')");
		rejects(target, "INSERT INTO items(id, quantity, item_code) VALUES (3, 1, 'ab')");
		rejects(target, "INSERT INTO items(id, quantity, item_code) VALUES (4, 1, 'abc')");
		sql(target, "INSERT INTO items(id, quantity, item_code) VALUES (5, 1, NULL), (6, 1, NULL)");
		// PostgreSQL stores ((quantity > 0) AND (length((item_code)::text) = 3)): a
		// second review changes nothing.
		final var job1 = Files.writeString(directory.resolve("t-" + id() + ".yaml"),
				"formatVersion: 1\ntables: [items]\nsource: from\ntarget: to\nsourceSchema: dbo\ntargetSchema: public\n"
						+ "schemaMode: APPLY_DIFFERENCES\ndataMode: SCHEMA_ONLY\nmappingFile: mapping.yaml\n");
		final String again = sql(
				new TransferJobExecutionService().review(job1, Map.of("from", source, "to", target), directory))
				.toLowerCase(java.util.Locale.ROOT);
		assertFalse(again.contains("check") || again.contains("index"), again);
		// MySQL has no filtered indexes: the unique one is not created, the other
		// covers every row.
		final String mysqlDatabase = "ck_" + id();
		final DataSource mysql = mysql(mysqlDatabase);
		final var job2 = Files.writeString(directory.resolve("t-" + id() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [items]\nsourceSchema: dbo\ntargetSchema: "
						+ mysqlDatabase + "\nschemaMode: CREATE_MISSING\nmappingFile: mapping.yaml\n");
		final var toMysql = new TransferJobExecutionService().review(job2, Map.of("from", source, "to", mysql),
				directory);
		final String mysqlDdl = sql(toMysql);
		assertFalse(mysqlDdl.contains("ux_items_code") || mysqlDdl.contains("WHERE"), mysqlDdl);
		assertTrue(mysqlDdl.contains("ix_items_qty"), mysqlDdl);
		assertTrue(warnings(toMysql, TransferSchemaChangeChecks.INDEX_PREDICATE_UNRESOLVED).getFirst()
				.contains("ux_items_code"), toMysql.prepared().warnings().toString());
		assertEquals(2, warnings(toMysql, TransferSchemaChangeChecks.INDEX_PREDICATE_DROPPED).size(),
				toMysql.prepared().warnings().toString());
		execute(toMysql, source, mysql);
	}

	/**
	 * SQL Server filtered indexes allow only comparisons: lower() has no
	 * translation.
	 */
	@Test
	void postgresPartialIndexesOnSqlServer() throws Exception {
		final DataSource source = postgres();
		sql(source, "CREATE TABLE items (id int NOT NULL PRIMARY KEY, code varchar(10))",
				"CREATE INDEX ix_lower ON items(code) WHERE lower(code) = 'a'",
				"CREATE UNIQUE INDEX ux_code ON items(code) WHERE code IS NOT NULL AND id > 0",
				"INSERT INTO items VALUES (1, 'a')");
		final String database = "CK_" + id();
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource target = sqlServer(database);
		final var review = review(source, "public", target, "dbo", "CREATE_MISSING");
		final String ddl = sql(review);
		assertFalse(ddl.contains("ix_lower"), ddl);
		assertTrue(ddl.contains("WHERE (code IS NOT NULL) AND (id > 0)"), ddl);
		assertTrue(warnings(review, TransferSchemaChangeChecks.INDEX_PREDICATE_UNRESOLVED).getFirst()
				.contains("filtered indexes allow only comparisons"), review.prepared().warnings().toString());
		execute(review, source, target);
		// SQL Server stores the filter as ([code] IS NOT NULL AND [id]>(0)): no
		// change is planned.
		final var again = review(source, "public", target, "dbo", "APPLY_DIFFERENCES");
		final String changes = sql(again).toLowerCase(java.util.Locale.ROOT);
		assertFalse(changes.contains("ux_code"), changes);
	}
}
