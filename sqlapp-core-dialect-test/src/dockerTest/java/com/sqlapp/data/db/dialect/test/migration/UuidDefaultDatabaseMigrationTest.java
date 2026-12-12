/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.dialect.ColumnMigration;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Difference;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Outcome;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Reads generated UUID defaults from SQL Server and PostgreSQL, converts them
 * for other products, creates the tables and checks the generated values.
 */
class UuidDefaultDatabaseMigrationTest {
	private static final String DATABASE = "UUID_DEFAULT_TEST";
	private static final String UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
	private static final MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));
	private static final MySQLContainer MYSQL = ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4"));
	private static final MariaDBContainer MARIADB = ReusableTestcontainers
			.configure(new MariaDBContainer("mariadb:11.8"));

	private static final String SQL_SERVER_TABLE = """
			CREATE TABLE dbo.u (
				id int NOT NULL PRIMARY KEY,
				native uniqueidentifier DEFAULT newid(),
				upper_text varchar(36) DEFAULT newid(),
				lower_text varchar(36) DEFAULT lower(CONVERT(varchar(36),newid())),
				hex char(32) DEFAULT replace(CONVERT(varchar(36),newid()),'-',''),
				bytes binary(16) DEFAULT CONVERT(binary(16),newid())
			)""";

	@BeforeAll
	static void start() throws SQLException {
		ReusableTestcontainers.start(SQL_SERVER);
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(MYSQL);
		ReusableTestcontainers.start(MARIADB);
		try (Connection connection = SQL_SERVER.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("IF DB_ID('" + DATABASE + "') IS NULL CREATE DATABASE " + DATABASE);
		}
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(SQL_SERVER);
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(MYSQL);
		ReusableTestcontainers.stop(MARIADB);
	}

	private static Connection sqlServer() throws SQLException {
		return DriverManager.getConnection(SQL_SERVER.getJdbcUrl() + ";databaseName=" + DATABASE,
				SQL_SERVER.getUsername(), SQL_SERVER.getPassword());
	}

	private static Table read(final Connection connection, final String schema, final String ddl, final String drop,
			final String name) throws Exception {
		try (var statement = connection.createStatement()) {
			statement.execute(drop);
			statement.execute(ddl);
		}
		final var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getSchemaReader()
				.getTableReader();
		reader.setCatalogName(connection.getCatalog());
		reader.setSchemaName(schema);
		reader.setObjectName(name);
		return reader.getAllFull(connection).getFirst();
	}

	private static Table sqlServerSource() throws Exception {
		try (var connection = sqlServer()) {
			return read(connection, "dbo", SQL_SERVER_TABLE, "DROP TABLE IF EXISTS dbo.u", "u");
		}
	}

	private static Dialect sqlServerDialect() throws SQLException {
		try (var connection = sqlServer()) {
			return DialectResolver.getInstance().getDialect(connection);
		}
	}

	private static Map<String, ColumnMigration.Result> convert(final Table source, final Dialect from, final Dialect to,
			final Table target) {
		final Map<String, ColumnMigration.Result> results = new LinkedHashMap<>();
		target.setCatalogName(null);
		target.setSchemaName(null);
		target.setCollation(null).setCharacterSet(null);
		// Keys and indexes carry product-specific options outside DEFAULT conversion.
		target.getConstraints().clear();
		target.getIndexes().clear();
		for (final Column column : source.getColumns()) {
			final var result = ColumnMigration.convert(column, from, to);
			results.put(column.getName(), result);
			target.getColumns().remove(column.getName());
			target.getColumns().add(result.candidate().clone().setCollation(null).setCharacterSet(null));
		}
		return results;
	}

	private static void create(final Connection connection, final Dialect dialect, final Table table)
			throws SQLException {
		try (var statement = connection.createStatement()) {
			for (final var operation : dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE)) {
				try {
					statement.execute(operation.getSqlText());
				} catch (final SQLException e) {
					throw new AssertionError(operation.getSqlText(), e);
				}
			}
		}
	}

	private static ResultSet insertAndSelect(final java.sql.Statement statement, final String table)
			throws SQLException {
		statement.executeUpdate("INSERT INTO " + table + "(id) VALUES (1)");
		final ResultSet rows = statement.executeQuery("SELECT * FROM " + table);
		assertTrue(rows.next());
		return rows;
	}

	private static void assertText(final String value, final boolean uppercase, final Character version) {
		assertTrue(value != null && value.matches(UUID), value);
		assertEquals(uppercase ? value.toUpperCase() : value.toLowerCase(), value);
		if (version != null) {
			assertEquals(version.charValue(), value.charAt(14), value);
		}
	}

	private static void assertHex(final String value, final boolean uppercase) {
		assertTrue(value != null && value.trim().matches("[0-9a-fA-F]{32}"), value);
		assertEquals(uppercase ? value.toUpperCase() : value.toLowerCase(), value);
	}

	private static String outcomes(final Map<String, ColumnMigration.Result> results) {
		final StringBuilder text = new StringBuilder();
		results.forEach((name, result) -> text.append(name).append('=').append(result.defaultValue().outcome())
				.append(' ').append(result.candidate().getDefaultValue()).append(' ')
				.append(result.defaultValue().differences()).append('\n'));
		return text.toString();
	}

	@Test
	void sqlServerToPostgres() throws Exception {
		final Table source = sqlServerSource();
		try (var connection = POSTGRES.createConnection("")) {
			final Dialect to = DialectResolver.getInstance().getDialect(connection);
			final Table target = source.clone();
			final var results = convert(source, sqlServerDialect(), to, target);
			final String report = outcomes(results);
			assertEquals("gen_random_uuid()", results.get("native").candidate().getDefaultValue(), report);
			assertEquals("upper((gen_random_uuid())::text)", results.get("upper_text").candidate().getDefaultValue(),
					report);
			assertEquals("(gen_random_uuid())::text", results.get("lower_text").candidate().getDefaultValue(), report);
			assertEquals("upper(replace((gen_random_uuid())::text, '-', ''))",
					results.get("hex").candidate().getDefaultValue(), report);
			assertEquals("uuid_send(gen_random_uuid())", results.get("bytes").candidate().getDefaultValue(), report);
			results.values().forEach(ColumnMigration.Result::requireComplete);
			try (var statement = connection.createStatement()) {
				statement.execute("DROP TABLE IF EXISTS u");
			}
			create(connection, to, target);
			try (var statement = connection.createStatement(); var rows = insertAndSelect(statement, "u")) {
				assertText(rows.getString("native"), false, '4');
				assertText(rows.getString("upper_text"), true, '4');
				assertText(rows.getString("lower_text"), false, '4');
				assertHex(rows.getString("hex"), true);
				assertEquals(16, rows.getBytes("bytes").length);
			}
		}
	}

	@Test
	void sqlServerToMysqlAndMariadb() throws Exception {
		final Table source = sqlServerSource();
		try (var connection = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(),
				MYSQL.getPassword())) {
			final Dialect to = DialectResolver.getInstance().getDialect(connection);
			final Table target = source.clone();
			final var results = convert(source, sqlServerDialect(), to, target);
			final String report = outcomes(results);
			assertEquals("(uuid_to_bin(uuid()))", results.get("native").candidate().getDefaultValue(), report);
			assertEquals(Outcome.CONVERTED_APPROXIMATE, results.get("native").defaultValue().outcome());
			assertEquals(java.util.List.of(Difference.UUID_VERSION),
					results.get("native").defaultValue().differences());
			assertEquals("(upper(uuid()))", results.get("upper_text").candidate().getDefaultValue(), report);
			assertEquals("(uuid())", results.get("lower_text").candidate().getDefaultValue(), report);
			try (var statement = connection.createStatement()) {
				statement.execute("DROP TABLE IF EXISTS u");
			}
			create(connection, to, target);
			try (var statement = connection.createStatement(); var rows = insertAndSelect(statement, "u")) {
				final byte[] bytes = rows.getBytes("native");
				assertEquals(16, bytes.length);
				assertEquals(1, (bytes[6] >> 4) & 0x0f);
				assertText(rows.getString("upper_text"), true, '1');
				assertText(rows.getString("lower_text"), false, '1');
				assertHex(rows.getString("hex"), true);
				assertEquals(16, rows.getBytes("bytes").length);
			}
		}
		try (var connection = DriverManager.getConnection(MARIADB.getJdbcUrl(), MARIADB.getUsername(),
				MARIADB.getPassword())) {
			final Dialect to = DialectResolver.getInstance().getDialect(connection);
			final Table target = source.clone();
			final var results = convert(source, sqlServerDialect(), to, target);
			final String report = outcomes(results);
			assertEquals("(unhex(replace(uuid_v4(),'-','')))", results.get("native").candidate().getDefaultValue(),
					report);
			assertEquals("(uuid_v4())", results.get("lower_text").candidate().getDefaultValue(), report);
			assertEquals(Outcome.CONVERTED_EXACT, results.get("lower_text").defaultValue().outcome());
			assertEquals("(upper(uuid_v4()))", results.get("upper_text").candidate().getDefaultValue(), report);
			results.values().forEach(ColumnMigration.Result::requireComplete);
			try (var statement = connection.createStatement()) {
				statement.execute("DROP TABLE IF EXISTS u");
			}
			create(connection, to, target);
			try (var statement = connection.createStatement(); var rows = insertAndSelect(statement, "u")) {
				final byte[] bytes = rows.getBytes("native");
				assertEquals(16, bytes.length);
				assertEquals(4, (bytes[6] >> 4) & 0x0f);
				assertText(rows.getString("lower_text"), false, '4');
				assertText(rows.getString("upper_text"), true, '4');
				assertHex(rows.getString("hex"), true);
			}
		}
	}

	@Test
	void sqlServerToSqlite() throws Exception {
		final Table source = sqlServerSource();
		try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
			final Dialect to = DialectResolver.getInstance().getDialect(connection);
			final Table target = source.clone();
			final var results = convert(source, sqlServerDialect(), to, target);
			final String report = outcomes(results);
			assertEquals(Outcome.CONVERTED_EXACT, results.get("lower_text").defaultValue().outcome(), report);
			create(connection, to, target);
			try (var statement = connection.createStatement(); var rows = insertAndSelect(statement, "u")) {
				final String text = rows.getString("lower_text");
				assertText(text, false, '4');
				assertTrue("89ab".indexOf(text.charAt(19)) >= 0, text);
				assertHex(rows.getString("hex"), true);
				assertEquals(16, rows.getBytes("bytes").length);
			}
		}
	}

	@Test
	void postgresToSqlServer() throws Exception {
		final Table source;
		final Dialect from;
		try (var connection = POSTGRES.createConnection("")) {
			from = DialectResolver.getInstance().getDialect(connection);
			source = read(connection, "public", """
					CREATE TABLE p (
						id int NOT NULL PRIMARY KEY,
						native uuid DEFAULT gen_random_uuid(),
						text_value varchar(36) DEFAULT gen_random_uuid()::text,
						hex char(32) DEFAULT replace(gen_random_uuid()::text, '-', '')
					)""", "DROP TABLE IF EXISTS p", "p");
		}
		try (var connection = sqlServer()) {
			final Dialect to = DialectResolver.getInstance().getDialect(connection);
			final Table target = source.clone();
			final var results = convert(source, from, to, target);
			final String report = outcomes(results);
			assertEquals("newid()", results.get("native").candidate().getDefaultValue(), report);
			assertEquals("lower(CONVERT(varchar(36),newid()))", results.get("text_value").candidate().getDefaultValue(),
					report);
			assertEquals("lower(replace(CONVERT(varchar(36),newid()),'-',''))",
					results.get("hex").candidate().getDefaultValue(), report);
			results.values().forEach(ColumnMigration.Result::requireComplete);
			target.setSchemaName("dbo");
			try (var statement = connection.createStatement()) {
				statement.execute("DROP TABLE IF EXISTS dbo.p");
			}
			create(connection, to, target);
			try (var statement = connection.createStatement(); var rows = insertAndSelect(statement, "dbo.p")) {
				assertText(rows.getString("native"), true, '4');
				assertText(rows.getString("text_value"), false, '4');
				assertHex(rows.getString("hex"), false);
			}
		}
	}
}
