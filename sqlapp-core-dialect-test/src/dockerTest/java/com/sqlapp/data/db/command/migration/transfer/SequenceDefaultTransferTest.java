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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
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
	private static final MySQLContainer MYSQL = ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4"));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(SQL_SERVER);
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(MARIADB);
		ReusableTestcontainers.start(MYSQL);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(SQL_SERVER);
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(MARIADB);
		ReusableTestcontainers.stop(MYSQL);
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
						+ " label varchar(20), note varchar(10) NULL DEFAULT 'd')",
				"INSERT INTO dbo.orders(label, note) VALUES ('a', NULL)", "INSERT INTO dbo.orders(label) VALUES ('b')",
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
		final TransferJobExecutionService.Review review;
		try {
			review = service.review(job, bindings, directory);
		} catch (final RuntimeException failure) {
			Throwable cause = failure;
			final var causes = new StringBuilder();
			while (cause != null) {
				causes.append(cause).append(" | ");
				cause = cause.getCause();
			}
			throw new AssertionError(causes.toString(), failure);
		}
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
		// Copied NULLs stay NULL; the target DEFAULT applies only to new rows.
		assertEquals(1, single(target, "SELECT count(*) FROM orders WHERE note IS NULL"));
		assertEquals(4, single(target, "SELECT count(*) FROM orders WHERE note = 'd'"));
	}

	@Test
	void postgresToSqlServer() throws Exception {
		final DataSource source = postgres("seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
		sql(source, "CREATE SEQUENCE order_seq START 100",
				// PostgreSQL reports the key's orders_pkey index too; it must not be created
				// twice.
				"CREATE TABLE orders (id bigint NOT NULL PRIMARY KEY DEFAULT nextval('order_seq'), label varchar(20),"
						+ " code varchar(10) UNIQUE)",
				"INSERT INTO orders(label, code) VALUES ('a', 'A'), ('b', 'B'), ('c', 'C')",
				"INSERT INTO orders(id, label, code) VALUES (500, 'x', 'X')");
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
	 * MySQL as a CREATE_MISSING target: databases are catalogs; MySQL has no
	 * sequences, so the DEFAULT is reported unresolved and left out while rows are
	 * copied with their keys.
	 */
	@Test
	void sqlServerToMysqlWithoutSequences() throws Exception {
		final DataSource source = sqlServerSource();
		final String database = "seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		try (var connection = java.sql.DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
				var statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + database);
		}
		final var target = new com.mysql.cj.jdbc.MysqlDataSource();
		target.setURL(MYSQL.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1"));
		target.setUser("root");
		target.setPassword(MYSQL.getPassword());
		final var job = Files.writeString(directory.resolve("transfer-mysql.yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [orders]\nsourceSchema: dbo\ntargetSchema: "
						+ database + "\nschemaMode: CREATE_MISSING\ninsertMethod: JDBC_BATCH\n");
		final var service = new TransferJobExecutionService();
		final var bindings = Map.<String, DataSource>of("from", source, "to", target);
		final var review = service.review(job, bindings, directory);
		final var plan = review.prepared().schemaPreparation();
		assertTrue(plan.sequences().isEmpty());
		assertTrue(
				plan.defaults().stream()
						.anyMatch(conversion -> conversion.column().equals("id") && conversion.isOpen()
								&& conversion.diagnostics().stream()
										.anyMatch(d -> d.code().equals("DEFAULT_SEQUENCE_UNSUPPORTED"))),
				plan.defaults().toString());
		final var outcome = service.execute(review, bindings);
		assertEquals(TransferJobExecutionService.Phase.COMPLETE, outcome.phase());
		assertEquals(4, single(target, "SELECT count(*) FROM orders"));
		assertEquals(500, single(target, "SELECT max(id) FROM orders"));
		assertEquals(1, single(target, "SELECT count(*) FROM orders WHERE note IS NULL"));
	}

	/**
	 * MariaDB as a CREATE_MISSING target: its driver reports databases as catalogs.
	 */
	@Test
	void sqlServerToMariadb() throws Exception {
		final DataSource source = sqlServerSource();
		final String database = "seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		final DataSource target = mariadb(database);
		final var outcome = transfer(source, target, database);
		final var counter = outcome.generatedKeyCounters().stream()
				.filter(result -> result.table().endsWith("order_seq")).findFirst().orElseThrow();
		assertEquals(Action.RESTARTED, counter.action(), outcome.generatedKeyCounters().toString());
		sql(target, "INSERT INTO orders(label) VALUES ('new')");
		assertEquals(501, single(target, "SELECT id FROM orders WHERE label = 'new'"));
		assertEquals(5, single(target, "SELECT count(*) FROM orders"));
		// Copied NULLs stay NULL; the target DEFAULT applies only to new rows.
		assertEquals(1, single(target, "SELECT count(*) FROM orders WHERE note IS NULL"));
		assertEquals(4, single(target, "SELECT count(*) FROM orders WHERE note = 'd'"));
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

	/**
	 * An existing PostgreSQL sequence is compared with the SQL Server source: the
	 * products' default limits match, another increment, limit or CYCLE does not.
	 */
	@Test
	void existingTargetSequenceIsCompared() throws Exception {
		final DataSource source = sqlServerSource();
		final DataSource same = postgres("seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
		sql(same, "CREATE SEQUENCE order_seq START 1");
		final DataSource other = postgres("seq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
		sql(other, "CREATE SEQUENCE order_seq INCREMENT 10 MAXVALUE 100 CYCLE");
		final var service = new TransferJobExecutionService();
		for (final DataSource target : List.of(same, other)) {
			final var job = Files.writeString(directory.resolve("transfer-" + UUID.randomUUID() + ".yaml"),
					"formatVersion: 1\nsource: from\ntarget: to\ntables: [orders]\nsourceSchema: dbo\n"
							+ "targetSchema: public\nschemaMode: CREATE_MISSING\n");
			final var review = service.review(job, Map.of("from", source, "to", target), directory);
			final var sequence = review.prepared().schemaPreparation().sequences().getFirst();
			assertEquals(TransferSequence.Action.USE_EXISTING, sequence.action());
			final String warning = review.prepared().warnings().stream()
					.filter(text -> text.startsWith(TransferSchemaChangeChecks.SEQUENCE_EXISTING)).findFirst()
					.orElseThrow();
			if (target == same) {
				assertEquals(List.of(), sequence.differences(), warning);
				assertTrue(warning.contains("match the source"), warning);
			} else {
				assertEquals(List.of("INCREMENT BY 10 (source 1)", "MAXVALUE 100 is below the source's next value 105",
						"CYCLE (source NO CYCLE)"), sequence.differences(), warning);
				assertTrue(warning.contains("alter or drop the target sequence"), warning);
			}
		}
	}
}
