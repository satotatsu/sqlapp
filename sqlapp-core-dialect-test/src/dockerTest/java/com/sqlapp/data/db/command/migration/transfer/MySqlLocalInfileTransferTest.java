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
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * Transfers into MySQL whose server leaves local_infile OFF (the 8.x default).
 */
class MySqlLocalInfileTransferTest {
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));
	private static final MySQLContainer MYSQL = ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4"));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(MYSQL);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(MYSQL);
	}

	private static String id() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private DataSource source() throws Exception {
		final String database = "pg_" + id();
		try (var connection = POSTGRES.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var source = new org.postgresql.ds.PGSimpleDataSource();
		source.setURL(POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
		source.setUser(POSTGRES.getUsername());
		source.setPassword(POSTGRES.getPassword());
		try (var connection = source.getConnection(); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE items (id bigint NOT NULL PRIMARY KEY, label varchar(20))");
			statement.execute("INSERT INTO items VALUES (1, 'a'), (2, NULL), (3, 'c')");
		}
		return source;
	}

	private DataSource target(final String database, final String parameters) throws Exception {
		try (var connection = java.sql.DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
				var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var target = new com.mysql.cj.jdbc.MysqlDataSource();
		target.setURL(MYSQL.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1") + parameters);
		target.setUser("root");
		target.setPassword(MYSQL.getPassword());
		return target;
	}

	private Path job(final String database, final String insertMethod) throws Exception {
		return Files.writeString(directory.resolve("transfer-" + id() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [items]\nsourceSchema: public\ntargetSchema: "
						+ database + "\nschemaMode: CREATE_MISSING\n"
						+ (insertMethod == null ? "" : "insertMethod: " + insertMethod + "\n"));
	}

	private static long count(final DataSource target, final String sql) throws Exception {
		try (var connection = target.getConnection();
				var statement = connection.createStatement();
				var result = statement.executeQuery(sql)) {
			result.next();
			return result.getLong(1);
		}
	}

	/**
	 * AUTO falls back to JDBC batches; the PostgreSQL key's NULLS LAST, which MySQL
	 * cannot state, does not stop CREATE TABLE.
	 */
	@Test
	void autoUsesJdbcBatchWhenLocalInfileIsOff() throws Exception {
		final String database = "li_" + id();
		final var target = target(database, "");
		final var bindings = Map.<String, DataSource>of("from", source(), "to", target);
		final var service = new TransferJobExecutionService();
		final var review = service.review(job(database, null), bindings, directory);
		assertFalse(review.prepared().warnings().stream().anyMatch(w -> w.contains("[SCHEMA_INDEX_TYPE]")),
				review.prepared().warnings()::toString);
		assertEquals(TransferJobExecutionService.Phase.COMPLETE, service.execute(review, bindings).phase());
		assertEquals(3, count(target, "SELECT count(*) FROM items"));
		assertEquals(1, count(target, "SELECT count(*) FROM items WHERE label IS NULL"));
	}

	/** NATIVE reports the disabled local files instead of a SQL error. */
	@Test
	void nativeReportsDisabledLocalInfile() throws Exception {
		final String database = "li_" + id();
		final var target = target(database, "?allowLoadLocalInfile=true");
		final var bindings = Map.<String, DataSource>of("from", source(), "to", target);
		final var service = new TransferJobExecutionService();
		final var review = service.review(job(database, "NATIVE"), bindings, directory);
		final var failure = assertThrows(TransferJobExecutionService.ExecutionException.class,
				() -> service.execute(review, bindings));
		final var diagnostic = failure.outcome().failureDiagnostic();
		assertEquals(TransferFailureDiagnostic.Kind.LOCAL_FILE_LOAD_DISABLED, diagnostic.kind(), diagnostic.toString());
		assertTrue(diagnostic.nextStep().contains("JDBC_BATCH"));
		assertEquals(0, count(target, "SELECT count(*) FROM items"));
	}
}
