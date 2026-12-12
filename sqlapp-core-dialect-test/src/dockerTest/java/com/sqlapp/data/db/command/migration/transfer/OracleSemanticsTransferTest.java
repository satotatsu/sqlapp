/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * Oracle semantics between products: '' is NULL, DATE keeps the time of day.
 */
class OracleSemanticsTransferTest {
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));
	private static final org.testcontainers.mssqlserver.MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new org.testcontainers.mssqlserver.MSSQLServerContainer(
					"mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());
	private static final OracleContainer ORACLE = ReusableTestcontainers.configure(
			new OracleContainer(System.getProperty("sqlapp.test.oracle.image", "gvenzl/oracle-free:23-slim-faststart"))
					.withStartupTimeout(java.time.Duration.ofMinutes(10)));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(ORACLE);
		ReusableTestcontainers.start(SQL_SERVER);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(ORACLE);
		ReusableTestcontainers.stop(SQL_SERVER);
	}

	private static String id() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
	}

	private static void sql(final DataSource source, final String... statements) throws Exception {
		try (Connection connection = source.getConnection(); var statement = connection.createStatement()) {
			for (final String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	private static List<String> rows(final DataSource source, final String query) throws Exception {
		final var rows = new ArrayList<String>();
		try (Connection connection = source.getConnection();
				var statement = connection.createStatement();
				var result = statement.executeQuery(query)) {
			final int count = result.getMetaData().getColumnCount();
			while (result.next()) {
				final var row = new ArrayList<String>();
				for (int i = 1; i <= count; i++) {
					final Object value = result.getObject(i);
					row.add(value instanceof java.sql.Clob ? result.getString(i) : String.valueOf(value));
				}
				rows.add(String.join("|", row));
			}
		}
		return rows;
	}

	private static DataSource postgres() throws Exception {
		final String database = "or_" + id();
		try (var connection = POSTGRES.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var value = new org.postgresql.ds.PGSimpleDataSource();
		value.setURL(POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
		value.setUser(POSTGRES.getUsername());
		value.setPassword(POSTGRES.getPassword());
		return value;
	}

	private static DataSource oracle() throws Exception {
		final var value = new oracle.jdbc.datasource.impl.OracleDataSource();
		value.setURL(ORACLE.getJdbcUrl());
		value.setUser(ORACLE.getUsername());
		value.setPassword(ORACLE.getPassword());
		return value;
	}

	private TransferJobExecutionService.Review review(final DataSource source, final String sourceSchema,
			final DataSource target, final String targetSchema, final String table) throws Exception {
		final var job = Files.writeString(directory.resolve("t-" + id() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [" + table + "]\nsourceSchema: " + sourceSchema
						+ "\ntargetSchema: " + targetSchema + "\nschemaMode: CREATE_MISSING\n");
		return new TransferJobExecutionService().review(job, Map.of("from", source, "to", target), directory);
	}

	private static List<String> warnings(final TransferJobExecutionService.Review review, final String code) {
		return review.prepared().warnings().stream().filter(w -> w.startsWith(code)).toList();
	}

	/**
	 * PostgreSQL to Oracle: the target table is found (the PostgreSQL database name
	 * is not used as Oracle catalog), and empty strings, which Oracle stores as
	 * NULL, are counted at review.
	 */
	@Test
	void postgresEmptyStringsToOracle() throws Exception {
		final DataSource source = postgres();
		final DataSource target = oracle();
		final String schema = ORACLE.getUsername().toUpperCase(java.util.Locale.ROOT);
		// Without empty strings the copy completes and verifies.
		final String clean = "ok_" + id();
		sql(source, "CREATE TABLE " + clean + " (id int PRIMARY KEY, label varchar(10) NOT NULL, note text)",
				"INSERT INTO " + clean + " VALUES (1, 'a', 'x'), (2, 'b', NULL)");
		final var cleanReview = review(source, "public", target, schema, clean);
		assertTrue(warnings(cleanReview, TransferEmptyStrings.CODE).isEmpty(),
				cleanReview.prepared().warnings().toString());
		assertEquals(TransferJobExecutionService.Phase.COMPLETE,
				new TransferJobExecutionService().execute(cleanReview, Map.of("from", source, "to", target)).phase());
		assertEquals(List.of("1|a|x", "2|b|null"), rows(target, "SELECT * FROM \"" + clean + "\" ORDER BY 1"));
		// NOT NULL: the copy cannot store them.
		final String required = "rq_" + id();
		sql(source, "CREATE TABLE " + required + " (id int PRIMARY KEY, label varchar(10) NOT NULL)",
				"INSERT INTO " + required + " VALUES (1, 'a'), (2, ''), (3, '')");
		final var requiredReview = review(source, "public", target, schema, required);
		final var notNull = warnings(requiredReview, TransferEmptyStrings.CODE);
		assertEquals(1, notNull.size(), requiredReview.prepared().warnings().toString());
		assertTrue(notNull.getFirst().contains("column label: 2 rows have an empty string")
				&& notNull.getFirst().contains("NOT NULL"), notNull.getFirst());
		assertThrows(TransferJobExecutionService.ExecutionException.class,
				() -> new TransferJobExecutionService().execute(requiredReview, Map.of("from", source, "to", target)));
		// Nullable: copied as NULL, what Oracle stores, and verification treats '' and
		// NULL as equal.
		final String optional = "op_" + id();
		sql(source, "CREATE TABLE " + optional + " (id int PRIMARY KEY, label varchar(10), padded varchar(10))",
				"INSERT INTO " + optional + " VALUES (1, '', ' '), (2, 'b', NULL)");
		final var optionalReview = review(source, "public", target, schema, optional);
		final var nullable = warnings(optionalReview, TransferEmptyStrings.CODE);
		// A single space is not empty and is kept.
		assertEquals(1, nullable.size(), optionalReview.prepared().warnings().toString());
		assertTrue(
				nullable.getFirst().contains("column label: 1 row has an empty string")
						&& nullable.getFirst().contains("verification treats '' and NULL as equal"),
				nullable.getFirst());
		final var outcome = new TransferJobExecutionService().execute(optionalReview,
				Map.of("from", source, "to", target));
		assertEquals(TransferJobExecutionService.Phase.COMPLETE, outcome.phase());
		assertTrue(outcome.verificationResult().isMatch(), String.valueOf(outcome.verificationResult()));
		assertEquals(List.of("1|null| ", "2|b|null"), rows(target, "SELECT * FROM \"" + optional + "\" ORDER BY 1"));
	}

	/** An Oracle DATE keeps its time of day on PostgreSQL. */
	@Test
	void oracleDatesKeepTheTimeOnPostgres() throws Exception {
		final DataSource source = oracle();
		final String table = "DT_" + id().toUpperCase(java.util.Locale.ROOT);
		sql(source, "CREATE TABLE " + table + " (id NUMBER(9) PRIMARY KEY, created DATE)",
				"INSERT INTO " + table + " VALUES (1, TO_DATE('2026-12-11 13:45:12','YYYY-MM-DD HH24:MI:SS'))",
				"INSERT INTO " + table + " VALUES (2, TO_DATE('2026-12-11','YYYY-MM-DD'))");
		final DataSource target = postgres();
		final var review = review(source, ORACLE.getUsername().toUpperCase(java.util.Locale.ROOT), target, "public",
				table);
		assertTrue(String
				.join("\n", review.prepared().schemaPreparation().statements().stream().map(s -> s.sql()).toList())
				.toUpperCase(java.util.Locale.ROOT).contains("TIMESTAMP"));
		assertEquals(TransferJobExecutionService.Phase.COMPLETE,
				new TransferJobExecutionService().execute(review, Map.of("from", source, "to", target)).phase());
		assertEquals(List.of("1|2026-12-11 13:45:12.0", "2|2026-12-11 00:00:00.0"),
				rows(target, "SELECT * FROM \"" + table + "\" ORDER BY 1"));
	}

	/**
	 * SQL Server to Oracle: an empty string is counted by its length in bytes, as
	 * {@code = ''} and LEN ignore trailing spaces; a value of spaces is kept.
	 */
	@Test
	void sqlServerEmptyStringsToOracle() throws Exception {
		final String database = "ES_" + id();
		final var master = new com.microsoft.sqlserver.jdbc.SQLServerDataSource();
		master.setURL(SQL_SERVER.getJdbcUrl());
		master.setUser(SQL_SERVER.getUsername());
		master.setPassword(SQL_SERVER.getPassword());
		sql(master, "CREATE DATABASE " + database);
		final var source = new com.microsoft.sqlserver.jdbc.SQLServerDataSource();
		source.setURL(SQL_SERVER.getJdbcUrl() + ";databaseName=" + database);
		source.setUser(SQL_SERVER.getUsername());
		source.setPassword(SQL_SERVER.getPassword());
		final String table = "ss_" + id();
		sql(source, "CREATE TABLE dbo." + table + " (id int PRIMARY KEY, label nvarchar(10))",
				"INSERT INTO dbo." + table + " VALUES (1, N''), (2, N'  '), (3, N'c')");
		final var review = review(source, "dbo", oracle(), ORACLE.getUsername().toUpperCase(java.util.Locale.ROOT),
				table);
		final var found = warnings(review, TransferEmptyStrings.CODE);
		assertEquals(1, found.size(), review.prepared().warnings().toString());
		assertTrue(found.getFirst().contains("column label: 1 row has an empty string"), found.getFirst());
	}
}
