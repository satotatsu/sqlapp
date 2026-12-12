/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * APPLY_DIFFERENCES from PostgreSQL, whose primary key and unique constraints
 * are also reported as indexes, plans only the real differences.
 */
class ConstraintIndexDifferenceTest {
	private static final MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(SQL_SERVER);
		ReusableTestcontainers.start(POSTGRES);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(SQL_SERVER);
		ReusableTestcontainers.stop(POSTGRES);
	}

	private static String id() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private static void sql(final DataSource source, final String... statements) throws Exception {
		try (var connection = source.getConnection(); var statement = connection.createStatement()) {
			for (final String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	@Test
	void postgresKeyIndexesAreNotPlannedAgain() throws Exception {
		final String database = "pg_" + id();
		try (var connection = POSTGRES.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var source = new org.postgresql.ds.PGSimpleDataSource();
		source.setURL(POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
		source.setUser(POSTGRES.getUsername());
		source.setPassword(POSTGRES.getPassword());
		sql(source, "CREATE TABLE orders (id bigint NOT NULL PRIMARY KEY, code varchar(10) UNIQUE, label varchar(20))",
				"CREATE INDEX orders_label_idx ON orders(label)");
		final String targetDatabase = "SQ_" + id();
		final var master = new com.microsoft.sqlserver.jdbc.SQLServerDataSource();
		master.setURL(SQL_SERVER.getJdbcUrl());
		master.setUser(SQL_SERVER.getUsername());
		master.setPassword(SQL_SERVER.getPassword());
		sql(master, "CREATE DATABASE " + targetDatabase);
		final var target = new com.microsoft.sqlserver.jdbc.SQLServerDataSource();
		target.setURL(SQL_SERVER.getJdbcUrl() + ";databaseName=" + targetDatabase);
		target.setUser(SQL_SERVER.getUsername());
		target.setPassword(SQL_SERVER.getPassword());
		// Same keys under the PostgreSQL names; label and its index are missing.
		sql(target, "CREATE TABLE dbo.orders (id bigint NOT NULL CONSTRAINT orders_pkey PRIMARY KEY,"
				+ " code varchar(10) NULL CONSTRAINT orders_code_key UNIQUE)");
		final var job = Files.writeString(directory.resolve("transfer.yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [orders]\nsourceSchema: public\n"
						+ "targetSchema: dbo\nschemaMode: APPLY_DIFFERENCES\ndataMode: SCHEMA_ONLY\n");
		final var bindings = Map.<String, DataSource>of("from", source, "to", target);
		final var review = new TransferJobExecutionService().review(job, bindings, directory);
		final String sql = review.prepared().schemaPreparation().statements().stream().map(statement -> statement.sql())
				.reduce("", (a, b) -> a + "\n" + b).toLowerCase(Locale.ROOT);
		assertTrue(sql.contains("label"), sql);
		assertTrue(sql.contains("orders_label_idx"), sql);
		assertFalse(sql.contains("index orders_pkey") || sql.contains("index orders_code_key"), sql);
		assertFalse(sql.contains("drop constraint") || sql.contains("alter column"), sql);
		assertFalse(review.prepared().warnings().stream().anyMatch(w -> w.contains("[SCHEMA_DATA_IMPACT]")),
				review.prepared().warnings()::toString);
		final var outcome = new TransferJobExecutionService().execute(review, bindings);
		assertEquals(TransferJobExecutionService.Phase.COMPLETE, outcome.phase());
	}
}
