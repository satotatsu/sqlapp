/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.jdbc.bulk.GeneratedKeyCounters.Action;

/**
 * Direct transfers that create the sequences column defaults use, start them
 * after the source and raise them past the copied keys.
 */
class SequenceDefaultTransferTest {
	private static final MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));
	private static final MariaDBContainer MARIADB = ReusableTestcontainers
			.configure(new MariaDBContainer("mariadb:11.8"));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(SQL_SERVER);
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(MARIADB);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(SQL_SERVER);
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(MARIADB);
	}

	private static DataSource sqlServer(final String database) {
		final var value = new com.microsoft.sqlserver.jdbc.SQLServerDataSource();
		value.setURL(SQL_SERVER.getJdbcUrl() + (database == null ? "" : ";databaseName=" + database));
		value.setUser(SQL_SERVER.getUsername());
		value.setPassword(SQL_SERVER.getPassword());
		return value;
	}

	private static DataSource postgres(final String database) throws Exception {
		try (var connection = POSTGRES.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var value = new org.postgresql.ds.PGSimpleDataSource();
		value.setURL(POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
		value.setUser(POSTGRES.getUsername());
		value.setPassword(POSTGRES.getPassword());
		return value;
	}

	private static DataSource mariadb(final String database) throws Exception {
		try (var connection = java.sql.DriverManager.getConnection(MARIADB.getJdbcUrl(), "root", MARIADB.getPassword());
				var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var value = new org.mariadb.jdbc.MariaDbDataSource();
		value.setUrl(MARIADB.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
		value.setUser("root");
		value.setPassword(MARIADB.getPassword());
		return value;
	}

	private static void sql(final DataSource source, final String... statements) throws Exception {
		try (Connection connection = source.getConnection(); var statement = connection.createStatement()) {
			for (final String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	private static long single(final DataSource source, final String sql) throws Exception {
		try (Connection connection = source.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}

	/**
	 * SQL Server source: order_seq starts at 100; 100..104 are used and 500 is an
	 * explicit key.
	 */
	private static DataSource sqlServerSource() throws Exception {
		final String database = "SEQ_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource source = sqlServer(database);
		sql(source, "CREATE SEQUENCE dbo.order_seq AS bigint START WITH 100 INCREMENT BY 1",
				"CREATE TABLE dbo.orders (id bigint NOT NULL PRIMARY KEY DEFAULT NEXT VALUE FOR dbo.order_seq,"
						+ " label varchar(20))",
				"INSERT INTO dbo.orders(label) VALUES ('a')", "INSERT INTO dbo.orders(label) VALUES ('b')",
				"INSERT INTO dbo.orders(label) VALUES ('c')", "SELECT NEXT VALUE FOR dbo.order_seq",
				"SELECT NEXT VALUE FOR dbo.order_seq", "INSERT INTO dbo.orders(id, label) VALUES (500, 'x')");
		return source;
	}

	private TransferJobExecutionService.Outcome transfer(final DataSource source, final DataSource target,
			final String targetSchema) throws Exception {
		return transfer(source, "dbo", target, targetSchema, 105);
	}

	private TransferJobExecutionService.Outcome transfer(final DataSource source, final String sourceSchema,
			final DataSource target, final String targetSchema, final long sourceNext) throws Exception {
		final var job = Files.writeString(directory.resolve("transfer-" + UUID.randomUUID() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [orders]\nsourceSchema: " + sourceSchema + "\n"
						+ (targetSchema == null ? "" : "targetSchema: " + targetSchema + "\n")
						+ "schemaMode: CREATE_MISSING\n");
		final var service = new TransferJobExecutionService();
		final var bindings = Map.of("from", source, "to", target);
		final var review = service.review(job, bindings, directory);
		final var sequences = review.prepared().schemaPreparation().sequences();
		assertEquals(1, sequences.size(), review.prepared().schemaPreparation().toString());
		assertEquals(TransferSequence.Action.CREATE, sequences.getFirst().action());
		assertEquals(BigInteger.valueOf(sourceNext), sequences.getFirst().sourceNext());
		assertTrue(review.prepared().schemaPreparation().statements().getFirst().sql().toUpperCase()
				.contains("CREATE SEQUENCE"), review.prepared().schemaPreparation().statements().toString());
		final TransferJobExecutionService.Outcome outcome;
		try {
			outcome = service.execute(review, bindings);
		} catch (final RuntimeException failure) {
			throw new AssertionError(review.prepared().schemaPreparation().statements().toString(), failure);
		}
		assertEquals(TransferJobExecutionService.Phase.COMPLETE, outcome.phase());
		return outcome;
	}

	@Test
	void sqlServerToPostgres() throws Exception {
		final DataSource source = sqlServerSource();
		final DataSource target = postgres("seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
		final var outcome = transfer(source, target, "public");
		final var counter = outcome.generatedKeyCounters().stream()
				.filter(result -> result.table().endsWith("order_seq")).findFirst().orElseThrow();
		assertEquals(Action.RESTARTED, counter.action(), outcome.generatedKeyCounters().toString());
		assertEquals(BigInteger.valueOf(501), counter.next());
		sql(target, "INSERT INTO orders(label) VALUES ('new')");
		assertEquals(501, single(target, "SELECT id FROM orders WHERE label = 'new'"));
		assertEquals(5, single(target, "SELECT count(*) FROM orders"));
	}

	@Test
	void postgresToSqlServer() throws Exception {
		final DataSource source = postgres("seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
		sql(source, "CREATE SEQUENCE order_seq START 100",
				// Without a primary key: the PostgreSQL key index is otherwise created twice on
				// SQL Server.
				"CREATE TABLE orders (id bigint NOT NULL DEFAULT nextval('order_seq'), label varchar(20))",
				"INSERT INTO orders(label) VALUES ('a'), ('b'), ('c')",
				"INSERT INTO orders(id, label) VALUES (500, 'x')");
		final String database = "SEQ_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource target = sqlServer(database);
		final var outcome = transfer(source, "public", target, "dbo", 103);
		final var counter = outcome.generatedKeyCounters().stream()
				.filter(result -> result.table().endsWith("order_seq")).findFirst().orElseThrow();
		assertEquals(Action.RESTARTED, counter.action(), outcome.generatedKeyCounters().toString());
		assertEquals(BigInteger.valueOf(501), counter.next());
		sql(target, "INSERT INTO dbo.orders(label) VALUES ('new')");
		assertEquals(501, single(target, "SELECT id FROM dbo.orders WHERE label = 'new'"));
	}

	/**
	 * MariaDB: CREATE SEQUENCE from the model, the converted DEFAULT, and the
	 * counter restart, without the transfer's schema checks.
	 */
	@Test
	void mariadbSequenceIsCreatedUsedAndRaised() throws Exception {
		final String database = "seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		final DataSource target = mariadb(database);
		final var dialect = com.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect(target.getConnection());
		final var sequence = new com.sqlapp.data.schemas.Sequence("order_seq").setSchemaName(database)
				.setStartValue(BigInteger.valueOf(105)).setIncrementBy(BigInteger.ONE);
		final var create = dialect.createSqlFactoryRegistry().createSql(sequence,
				com.sqlapp.data.db.sql.SqlType.CREATE);
		final String expression = dialect.getDefaultExpressionSupport().sequenceNextValue(database, "order_seq");
		assertEquals("(NEXT VALUE FOR " + database + ".order_seq)", expression);
		sql(target, create.getFirst().getSqlText(),
				"CREATE TABLE orders (id bigint NOT NULL PRIMARY KEY DEFAULT " + expression + ", label varchar(20))",
				"INSERT INTO orders(id, label) VALUES (500, 'x')");
		try (var connection = target.getConnection()) {
			final var result = com.sqlapp.jdbc.bulk.GeneratedKeyCounters.synchronizeSequence(connection, database,
					"order_seq", BigInteger.ONE, BigInteger.valueOf(105),
					java.util.List.of(java.util.Map.entry(new com.sqlapp.data.schemas.Table("orders"),
							new com.sqlapp.data.schemas.Column("id"))));
			assertEquals(Action.RESTARTED, result.action(), result.toString());
			assertEquals(BigInteger.valueOf(501), result.next());
			final var again = com.sqlapp.jdbc.bulk.GeneratedKeyCounters.synchronizeSequence(connection, database,
					"order_seq", BigInteger.ONE, BigInteger.valueOf(105),
					java.util.List.of(java.util.Map.entry(new com.sqlapp.data.schemas.Table("orders"),
							new com.sqlapp.data.schemas.Column("id"))));
			assertEquals(Action.ALREADY_SAFE, again.action(), again.toString());
		}
		sql(target, "INSERT INTO orders(label) VALUES ('new')");
		assertEquals(501, single(target, "SELECT id FROM orders WHERE label = 'new'"));
	}

	@Test
	void unmovedSequenceStaysWhenAlreadyPastTheKeys() throws Exception {
		final String database = "SEQ_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		sql(sqlServer(null), "CREATE DATABASE " + database);
		final DataSource source = sqlServer(database);
		sql(source, "CREATE SEQUENCE dbo.order_seq AS bigint START WITH 100 INCREMENT BY 1",
				"CREATE TABLE dbo.orders (id bigint NOT NULL PRIMARY KEY DEFAULT NEXT VALUE FOR dbo.order_seq,"
						+ " label varchar(20))",
				"INSERT INTO dbo.orders(label) VALUES ('a')");
		for (int i = 0; i < 4; i++) {
			sql(source, "SELECT NEXT VALUE FOR dbo.order_seq");
		}
		final DataSource target = postgres("seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
		final var outcome = transfer(source, target, "public");
		final var counter = outcome.generatedKeyCounters().stream()
				.filter(result -> result.table().endsWith("order_seq")).findFirst().orElseThrow();
		assertEquals(Action.ALREADY_SAFE, counter.action(), outcome.generatedKeyCounters().toString());
		sql(target, "INSERT INTO orders(label) VALUES ('new')");
		assertEquals(105, single(target, "SELECT id FROM orders WHERE label = 'new'"));
	}
}
