/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mysql.MySQLContainer;

import com.mysql.cj.jdbc.MysqlDataSource;
import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult.Status;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.exceptions.CommandException;

/**
 * Expiry on MySQL through the apply command: the detach by
 * {@code EXCHANGE PARTITION}, its finish after an interruption, archive by
 * {@code RENAME TABLE} and drop. See {@code docs/development/partition-mysql.md}.
 * Each run is a new command with the same records directory, as consecutive
 * scheduled runs are; the drop delay is passed by moving the confirmation time
 * in the records back. Runs with the real clock, around the current month in
 * UTC.
 */
class MySqlPartitionExpiryTest {

	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");

	private static final Set<PartitionExpiry.Action> ALL = Set.of(PartitionExpiry.Action.DETACH,
			PartitionExpiry.Action.ARCHIVE, PartitionExpiry.Action.DROP);

	private static final Set<PartitionExpiry.Action> WITH_FINALIZE = Set.of(PartitionExpiry.Action.DETACH,
			PartitionExpiry.Action.FINALIZE);

	@TempDir
	Path directory;

	private static MySQLContainer main;

	private static int tables;

	@BeforeAll
	static void startMain() throws SQLException {
		main = container("mysql:8.4");
		main.start();
		prepare(main);
	}

	@AfterAll
	static void stopMain() {
		if (main != null) {
			main.stop();
		}
	}

	private static MySQLContainer container(String image) {
		return new MySQLContainer(image).withCommand("--default-time-zone=+00:00")
				.withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true");
	}

	private static void prepare(MySQLContainer db) throws SQLException {
		try (Connection connection = root(db).getConnection(); Statement sql = connection.createStatement()) {
			sql.execute("CREATE DATABASE IF NOT EXISTS arch");
		}
	}

	/** The root user, which has {@code PROCESS}. */
	private static MysqlDataSource root(MySQLContainer db) {
		MysqlDataSource dataSource = new MysqlDataSource();
		dataSource.setURL(db.getJdbcUrl());
		dataSource.setUser("root");
		dataSource.setPassword(db.getPassword());
		return dataSource;
	}

	/** The test user: every privilege on {@code test}, no {@code PROCESS}. */
	private static MysqlDataSource user(MySQLContainer db) {
		MysqlDataSource dataSource = new MysqlDataSource();
		dataSource.setURL(db.getJdbcUrl());
		dataSource.setUser(db.getUsername());
		dataSource.setPassword(db.getPassword());
		return dataSource;
	}

	private static LocalDate thisMonth() {
		return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
	}

	private static String partition(String table, LocalDate month) {
		return table + "_p" + MONTH.format(month);
	}

	/** A table by month from 6 months ago to next month, one row a month. */
	private static String createTable(Connection connection) throws SQLException {
		String table = "events" + (++tables);
		LocalDate from = thisMonth().minusMonths(6);
		List<String> partitions = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			LocalDate month = from.plusMonths(i);
			partitions.add("PARTITION " + partition(table, month) + " VALUES LESS THAN ('" + month.plusMonths(1) + "')");
		}
		try (Statement sql = connection.createStatement()) {
			sql.execute("CREATE TABLE test." + table + " (id bigint NOT NULL AUTO_INCREMENT, created date NOT NULL,"
					+ " note varchar(10), PRIMARY KEY (id, created), KEY " + table + "_note (note))"
					+ " PARTITION BY RANGE COLUMNS(created) (" + String.join(", ", partitions) + ")");
			for (int i = 0; i < 8; i++) {
				sql.execute("INSERT INTO test." + table + " (created, note) VALUES ('" + from.plusMonths(i).plusDays(4)
						+ "', 'n')");
			}
		}
		return table;
	}

	private File policy(String table, String extra) throws Exception {
		Path file = directory.resolve("policies-" + table + ".yaml");
		Files.writeString(file, """
				policies:
				  - id: %s
				    table: test.%s
				    interval: MONTH
				    timeZone: UTC
				    retention:
				      months: 2
				    expiry:
				      action: DETACH
				      mode: NORMAL
				%s""".formatted(table, table, extra.indent(6)), StandardCharsets.UTF_8);
		return file.toFile();
	}

	private ApplyPartitionMaintenanceCommand apply(MysqlDataSource dataSource, File policy,
			Set<PartitionExpiry.Action> allowed) {
		ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policy);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.setAllowedExpiryOperations(allowed);
		command.setLockTimeout(Duration.ofSeconds(1));
		return command;
	}

	private PartitionParentApplyResult run(MysqlDataSource dataSource, File policy, Set<PartitionExpiry.Action> allowed) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy, allowed);
		command.run();
		return command.getResult().results().getFirst();
	}

	private PartitionParentApplyResult runFailing(MysqlDataSource dataSource, File policy,
			Set<PartitionExpiry.Action> allowed) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy, allowed);
		assertThrows(CommandException.class, command::run);
		return command.getResult().results().getFirst();
	}

	/** Moves every confirmation time in the records back, as if months had passed. */
	private void age() throws Exception {
		try (Stream<Path> files = Files.walk(directory.resolve("runs"))) {
			for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
				String json = Files.readString(file, StandardCharsets.UTF_8);
				Files.writeString(file, json.replaceAll("\"confirmedAt\" : \"[^\"]+\"",
						"\"confirmedAt\" : \"2020-06-01T00:00:00Z\""), StandardCharsets.UTF_8);
			}
		}
	}

	private static String query(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	/** @return the database of a base table, or {@code null} */
	private static String schemaOf(Connection connection, String table) throws SQLException {
		return query(connection, "SELECT TABLE_SCHEMA FROM information_schema.TABLES WHERE TABLE_NAME = '" + table
				+ "' AND TABLE_TYPE = 'BASE TABLE'");
	}

	private static List<String> partitions(Connection connection, String table) throws SQLException {
		List<String> names = new ArrayList<>();
		try (Statement sql = connection.createStatement(); ResultSet rs = sql.executeQuery(
				"SELECT PARTITION_NAME FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = 'test' AND TABLE_NAME = '"
						+ table + "' ORDER BY PARTITION_ORDINAL_POSITION")) {
			while (rs.next()) {
				names.add(rs.getString(1));
			}
		}
		return names;
	}

	private static String partitionId(Connection connection, String table, String partition) throws SQLException {
		return query(connection, "SELECT TABLE_ID FROM information_schema.INNODB_TABLES WHERE NAME = 'test/" + table
				+ "#p#" + partition.toLowerCase() + "'");
	}

	private static String tableId(Connection connection, String schema, String table) throws SQLException {
		return query(connection,
				"SELECT TABLE_ID FROM information_schema.INNODB_TABLES WHERE NAME = '" + schema + "/" + table + "'");
	}

	private static String userLocks(Connection connection) throws SQLException {
		return query(connection, "SELECT COUNT(*) FROM performance_schema.metadata_locks WHERE OBJECT_TYPE = "
				+ "'USER LEVEL LOCK' AND OBJECT_NAME LIKE 'sqlapp:partition:%'");
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:8.0", "mysql:8.4", "mysql:9" })
	void detachesThenArchivesThenDropsInLaterRuns(String image) throws Exception {
		try (MySQLContainer db = container(image)) {
			db.start();
			prepare(db);
			MysqlDataSource dataSource = root(db);
			try (Connection connection = dataSource.getConnection()) {
				String table = createTable(connection);
				String oldest = partition(table, thisMonth().minusMonths(6));
				String next = partition(table, thisMonth().minusMonths(5));
				String id = partitionId(connection, table, oldest);
				File policy = policy(table, """
						archive:
						  schema: arch
						drop:
						  after:
						    months: 3
						""");
				PartitionParentApplyResult first = run(dataSource, policy, ALL);
				assertEquals(Status.APPLIED, first.expiry().status(), first.expiry().message());
				assertFalse(partitions(connection, table).contains(oldest));
				// the detached table keeps the rows, the indexes and the id of the partition
				assertEquals("1", query(connection, "SELECT COUNT(*) FROM test." + oldest));
				assertEquals(id, tableId(connection, "test", oldest));
				assertEquals("1", query(connection, "SELECT COUNT(*) FROM information_schema.STATISTICS WHERE "
						+ "TABLE_SCHEMA = 'test' AND TABLE_NAME = '" + oldest + "' AND INDEX_NAME = '" + table + "_note'"));
				assertEquals(Status.NO_CHANGE, first.archive().status(), first.archive().message());
				assertEquals("7", query(connection, "SELECT COUNT(*) FROM test." + table));

				PartitionParentApplyResult second = run(dataSource, policy, ALL);
				assertEquals(Status.APPLIED, second.archive().status(), second.archive().message());
				assertEquals("arch", schemaOf(connection, oldest));
				assertEquals(id, tableId(connection, "arch", oldest));
				assertEquals(Status.APPLIED, second.expiry().status(), second.expiry().message());
				assertEquals("test", schemaOf(connection, next));
				assertEquals(Status.NO_CHANGE, second.drop().status(), second.drop().message());

				age();
				PartitionParentApplyResult third = run(dataSource, policy, ALL);
				assertEquals(Status.APPLIED, third.drop().status(), third.drop().message());
				assertEquals(List.of("DROP TABLE `arch`.`" + oldest + "`"), third.drop().executedSql());
				assertNull(schemaOf(connection, oldest));
				assertEquals(Status.APPLIED, third.archive().status(), third.archive().message());
				assertEquals("arch", schemaOf(connection, next));
				assertEquals("0", userLocks(connection));
				assertEquals("0", query(connection, "SELECT COUNT(*) FROM performance_schema.metadata_locks WHERE "
						+ "OBJECT_SCHEMA IN ('test', 'arch') AND OWNER_THREAD_ID <> PS_CURRENT_THREAD_ID()"));
			}
		}
	}

	@Test
	void finishesADetachInterruptedBeforeTheExchange() throws Exception {
		MysqlDataSource dataSource = root(main);
		try (Connection connection = dataSource.getConnection(); Connection reader = dataSource.getConnection()) {
			String table = createTable(connection);
			String oldest = partition(table, thisMonth().minusMonths(6));
			String id = partitionId(connection, table, oldest);
			File policy = policy(table, "");
			reader.setAutoCommit(false);
			try (Statement sql = reader.createStatement()) {
				// an open transaction that read the table: LOCK TABLES waits for it
				sql.executeQuery("SELECT COUNT(*) FROM test." + table).close();
				PartitionParentApplyResult failed = runFailing(dataSource, policy, ALL);
				assertEquals(Status.PENDING_DETACH, failed.expiry().status(), failed.expiry().message());
			} finally {
				reader.rollback();
			}
			// the new table is there, empty; the partition still has the rows
			assertEquals("0", query(connection, "SELECT COUNT(*) FROM test." + oldest));
			assertTrue(partitions(connection, table).contains(oldest));
			// without finalizePending nothing new starts
			PartitionParentApplyResult blocked = runFailing(dataSource, policy, WITH_FINALIZE);
			assertEquals(Status.PENDING_DETACH, blocked.expiry().status(), blocked.expiry().message());

			File finish = policy(table, "finalizePending: true");
			PartitionParentApplyResult notAllowed = runFailing(dataSource, finish, ALL);
			assertEquals(Status.NOT_ALLOWED, notAllowed.recovery().status(), notAllowed.recovery().message());
			PartitionParentApplyResult finished = run(dataSource, finish, WITH_FINALIZE);
			assertEquals(Status.APPLIED, finished.recovery().status(), finished.recovery().message());
			assertTrue(finished.recovery().executedSql().stream().anyMatch(s -> s.contains("EXCHANGE PARTITION")),
					finished.recovery().executedSql().toString());
			assertFalse(finished.recovery().executedSql().stream().anyMatch(s -> s.startsWith("CREATE TABLE")),
					finished.recovery().executedSql().toString());
			assertFalse(partitions(connection, table).contains(oldest));
			assertEquals("1", query(connection, "SELECT COUNT(*) FROM test." + oldest));
			assertEquals(id, tableId(connection, "test", oldest));
			// the finish counts toward maxPerRun: the next partition waits for the next run
			assertTrue(partitions(connection, table).contains(partition(table, thisMonth().minusMonths(5))));
			assertEquals("0", userLocks(connection));
		}
	}

	@Test
	void finishesADetachInterruptedAfterTheExchange() throws Exception {
		MysqlDataSource dataSource = root(main);
		try (Connection connection = dataSource.getConnection(); Connection reader = dataSource.getConnection()) {
			String table = createTable(connection);
			String oldest = partition(table, thisMonth().minusMonths(6));
			File policy = policy(table, "finalizePending: true");
			reader.setAutoCommit(false);
			try (Statement sql = reader.createStatement()) {
				sql.executeQuery("SELECT COUNT(*) FROM test." + table).close();
				runFailing(dataSource, policy, WITH_FINALIZE);
			} finally {
				reader.rollback();
			}
			// as if the run had stopped between the exchange and the drop
			try (Statement sql = connection.createStatement()) {
				sql.execute("ALTER TABLE test." + table + " EXCHANGE PARTITION " + oldest + " WITH TABLE test." + oldest);
			}
			PartitionParentApplyResult finished = run(dataSource, policy, WITH_FINALIZE);
			assertEquals(Status.APPLIED, finished.recovery().status(), finished.recovery().message());
			assertFalse(finished.recovery().executedSql().stream().anyMatch(s -> s.contains("EXCHANGE PARTITION")),
					finished.recovery().executedSql().toString());
			assertFalse(partitions(connection, table).contains(oldest));
			assertEquals("1", query(connection, "SELECT COUNT(*) FROM test." + oldest));
		}
	}

	@Test
	void stopsWhenThePartitionAndTheNewTableBothHaveRows() throws Exception {
		MysqlDataSource dataSource = root(main);
		try (Connection connection = dataSource.getConnection(); Connection reader = dataSource.getConnection()) {
			String table = createTable(connection);
			String oldest = partition(table, thisMonth().minusMonths(6));
			File policy = policy(table, "finalizePending: true");
			reader.setAutoCommit(false);
			try (Statement sql = reader.createStatement()) {
				sql.executeQuery("SELECT COUNT(*) FROM test." + table).close();
				runFailing(dataSource, policy, WITH_FINALIZE);
			} finally {
				reader.rollback();
			}
			try (Statement sql = connection.createStatement()) {
				sql.execute("INSERT INTO test." + oldest + " (created, note) VALUES ('"
						+ thisMonth().minusMonths(6).plusDays(9) + "', 'x')");
			}
			PartitionParentApplyResult stopped = runFailing(dataSource, policy, WITH_FINALIZE);
			assertEquals(Status.PENDING_DETACH, stopped.recovery().status(), stopped.recovery().message());
			assertTrue(stopped.recovery().message().contains("have rows"), stopped.recovery().message());
			// nothing was exchanged or dropped
			assertTrue(partitions(connection, table).contains(oldest));
			assertEquals("1", query(connection, "SELECT COUNT(*) FROM test." + table + " PARTITION (" + oldest + ")"));
			assertEquals("1", query(connection, "SELECT COUNT(*) FROM test." + oldest));
			assertEquals("0", userLocks(connection));
			assertEquals("0", query(connection, "SELECT COUNT(*) FROM performance_schema.metadata_locks WHERE "
					+ "OBJECT_SCHEMA = 'test' AND OBJECT_NAME = '" + table + "' AND OWNER_THREAD_ID <> PS_CURRENT_THREAD_ID()"));
		}
	}

	@Test
	void needsTheProcessPrivilege() throws Exception {
		try (Connection connection = root(main).getConnection()) {
			String table = createTable(connection);
			PartitionParentApplyResult result = runFailing(user(main), policy(table, ""), ALL);
			assertEquals(Status.NOT_APPLIED, result.expiry().status(), result.expiry().message());
			assertTrue(result.expiry().message().contains("PROCESS"), result.expiry().message());
			assertEquals(8, partitions(connection, table).size());
		}
	}

	@Test
	void aViewOnTheDetachedTableStopsTheDrop() throws Exception {
		MysqlDataSource dataSource = root(main);
		try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
			String table = createTable(connection);
			String oldest = partition(table, thisMonth().minusMonths(6));
			File policy = policy(table, """
					drop:
					  after:
					    days: 30
					""");
			run(dataSource, policy, ALL);
			sql.execute("CREATE VIEW test." + table + "_old AS SELECT * FROM test." + oldest);
			age();
			PartitionParentApplyResult stopped = runFailing(dataSource, policy, ALL);
			assertEquals(Status.NOT_APPLIED, stopped.drop().status(), stopped.drop().message());
			assertTrue(stopped.drop().message().contains("Views use"), stopped.drop().message());
			assertEquals("test", schemaOf(connection, oldest));
			sql.execute("DROP VIEW test." + table + "_old");
			PartitionParentApplyResult dropped = run(dataSource, policy, ALL);
			assertEquals(Status.APPLIED, dropped.drop().status(), dropped.drop().message());
			assertNull(schemaOf(connection, oldest));
		}
	}
}
