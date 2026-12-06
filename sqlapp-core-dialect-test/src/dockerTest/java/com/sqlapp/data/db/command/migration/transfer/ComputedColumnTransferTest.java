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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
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
}
