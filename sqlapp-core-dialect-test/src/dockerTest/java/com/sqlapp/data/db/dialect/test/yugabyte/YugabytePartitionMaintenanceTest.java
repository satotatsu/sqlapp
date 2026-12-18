/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.yugabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.exceptions.CommandException;

/**
 * Partition maintenance on YugabyteDB YSQL 15, which is enabled on condition:
 * DDL in the transaction of the apply ({@code ysql_yb_ddl_transaction_block_enabled})
 * for any change, and table-level locks
 * ({@code enable_object_locking_for_table_locks}) for archive and drop. Each
 * case starts its own cluster, because both are server flags.
 */
class YugabytePartitionMaintenanceTest {

	private static final String IMAGE = System.getProperty("sqlapp.test.yugabyte.image",
			"yugabytedb/yugabyte:2026.1.2.0-b137");

	private static final String DDL_FLAG = "ysql_yb_ddl_transaction_block_enabled=true";

	private static final String LOCK_FLAG = "enable_object_locking_for_table_locks=true";

	private static final Set<PartitionExpiry.Action> ALL = Set.of(PartitionExpiry.Action.DETACH,
			PartitionExpiry.Action.ARCHIVE, PartitionExpiry.Action.DROP);

	@TempDir
	Path directory;

	/** A cluster started with {@code flags}, given to the masters and the tablet servers. */
	private static GenericContainer<?> cluster(String... flags) {
		GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(5433)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));
		if (flags.length == 0) {
			return container.withCommand("bin/yugabyted", "start", "--background=false");
		}
		String names = String.join(",", Stream.of(flags).map(f -> f.substring(0, f.indexOf('='))).toList());
		String all = String.join(",", flags) + ",allowed_preview_flags_csv={" + names + "}";
		return container.withCommand("bin/yugabyted", "start", "--background=false", "--tserver_flags=" + all,
				"--master_flags=" + all);
	}

	private static PGSimpleDataSource start(GenericContainer<?> container) throws Exception {
		container.start();
		PGSimpleDataSource dataSource = new PGSimpleDataSource();
		dataSource.setUrl("jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5433)
				+ "/yugabyte?connectTimeout=5&socketTimeout=60");
		dataSource.setUser("yugabyte");
		dataSource.setPassword("yugabyte");
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
				statement.execute("SELECT 1");
				return dataSource;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(1000);
			}
		}
		throw new IllegalStateException("YSQL did not become ready", last);
	}

	/** A table partitioned by month with August 2026 to January 2027. */
	private static void createTable(Statement sql, String table) throws SQLException {
		sql.execute("CREATE SCHEMA IF NOT EXISTS archive");
		sql.execute("CREATE TABLE public." + table
				+ " (id int NOT NULL, created date NOT NULL, note text) PARTITION BY RANGE (created)");
		for (int month = 8; month <= 13; month++) {
			int year = month > 12 ? 2027 : 2026;
			int m = month > 12 ? month - 12 : month;
			String from = String.format("%d-%02d-01", year, m);
			String to = m == 12 ? (year + 1) + "-01-01" : String.format("%d-%02d-01", year, m + 1);
			String name = table + String.format("_p%d%02d", year, m);
			sql.execute("CREATE TABLE public." + name + " PARTITION OF public." + table + " (PRIMARY KEY (id))"
					+ " FOR VALUES FROM ('" + from + "') TO ('" + to + "')");
			sql.execute("INSERT INTO public." + table + " VALUES (" + month + ", '" + from + "', 'n')");
		}
	}

	private File policy(String table) throws Exception {
		Path file = directory.resolve("policies-" + table + ".yaml");
		Files.writeString(file, """
				policies:
				  - id: %s
				    table: public.%s
				    interval: MONTH
				    timeZone: Asia/Tokyo
				    retention:
				      months: 2
				    expiry:
				      action: DETACH
				      mode: NORMAL
				      archive:
				        schema: archive
				      drop:
				        after:
				          months: 3
				""".formatted(table, table), StandardCharsets.UTF_8);
		return file.toFile();
	}

	private ApplyPartitionMaintenanceCommand apply(PGSimpleDataSource dataSource, File policy) {
		ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policy);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.setAllowedExpiryOperations(ALL);
		command.setLockTimeout(Duration.ofMillis(500));
		return command;
	}

	private PartitionParentApplyResult run(PGSimpleDataSource dataSource, File policy) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy);
		command.run();
		return command.getResult().results().getFirst();
	}

	private PartitionParentApplyResult runFailing(PGSimpleDataSource dataSource, File policy) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy);
		assertThrows(CommandException.class, command::run);
		return command.getResult().results().getFirst();
	}

	/** Moves every confirmation time in the records back, as if months had passed. */
	private void age() throws Exception {
		try (Stream<Path> files = Files.walk(directory.resolve("runs"))) {
			for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
				String json = Files.readString(file, StandardCharsets.UTF_8);
				Files.writeString(file, json.replaceAll("\"confirmedAt\" : \"[^\"]+\"",
						"\"confirmedAt\" : \"2026-06-01T00:00:00Z\""), StandardCharsets.UTF_8);
			}
		}
	}

	private static String query(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static String schemaOf(Connection connection, String table) throws SQLException {
		return query(connection, "SELECT n.nspname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
				+ "WHERE c.relname = '" + table + "'");
	}

	private static String partitionOf(Connection connection, String table) throws SQLException {
		return query(connection, "SELECT relispartition::text FROM pg_class WHERE relname = '" + table + "'");
	}

	/**
	 * A table partitioned by month with a default partition that holds 2 rows of
	 * this month, 1 of the next month and 1 two years ahead, and no partition of
	 * this or the next month.
	 */
	private static void createTableWithDefaultRows(Statement sql, String table) throws SQLException {
		LocalDate month = LocalDate.now(ZoneId.of("Asia/Tokyo")).withDayOfMonth(1);
		sql.execute("CREATE TABLE public." + table
				+ " (id bigint GENERATED BY DEFAULT AS IDENTITY, created date NOT NULL, note text) PARTITION BY RANGE (created)");
		sql.execute("CREATE INDEX " + table + "_created ON public." + table + " (created)");
		sql.execute("CREATE TABLE public." + table + "_default PARTITION OF public." + table + " DEFAULT");
		for (LocalDate day : List.of(month, month.plusDays(1), month.plusMonths(1), month.plusYears(2))) {
			sql.execute("INSERT INTO public." + table + " (created) VALUES ('" + day + "')");
		}
	}

	private File movePolicy(String table) throws Exception {
		Path file = directory.resolve("policies-" + table + ".yaml");
		Files.writeString(file, """
				policies:
				  - id: %s
				    table: public.%s
				    interval: MONTH
				    timeZone: Asia/Tokyo
				    defaultPartition:
				      moveRows: true
				      maxRows: 10
				""".formatted(table, table), StandardCharsets.UTF_8);
		return file.toFile();
	}

	private PartitionParentApplyResult move(PGSimpleDataSource dataSource, File policy, boolean failing) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy);
		command.setAllowDefaultRowMove(true);
		if (failing) {
			assertThrows(CommandException.class, command::run);
		} else {
			command.run();
		}
		return command.getResult().results().getFirst();
	}

	@Test
	void detachesArchivesAndDropsWithTransactionalDdlAndTableLocks() throws Exception {
		try (GenericContainer<?> container = cluster(DDL_FLAG, LOCK_FLAG)) {
			PGSimpleDataSource dataSource = start(container);
			try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement();
					Connection other = dataSource.getConnection(); Statement holder = other.createStatement()) {
				System.out.println("YSQL version: " + query(connection, "SELECT version()"));
				createTable(sql, "events");
				File policy = policy("events");
				PartitionParentApplyResult first = run(dataSource, policy);
				assertEquals(PartitionExpiryResult.Status.APPLIED, first.expiry().status(), first.expiry().message());
				assertEquals("false", partitionOf(connection, "events_p202608"));
				assertEquals(PartitionExpiryResult.Status.NO_CHANGE, first.archive().status(),
						first.archive().message());

				// a lock on the table: 2025.2 ends the wait with XX000 after about 2 seconds,
				// 2026.1 with 55P03 at lock_timeout
				other.setAutoCommit(false);
				holder.execute("LOCK TABLE public.events_p202608 IN ACCESS SHARE MODE");
				PartitionParentApplyResult locked = runFailing(dataSource, policy);
				assertEquals(PartitionExpiryResult.Status.FAILED, locked.archive().status());
				assertEquals(FailureKind.LOCK_TIMEOUT, locked.archive().failureKind(), locked.archive().message());
				assertTrue(Set.of("XX000", "55P03").contains(locked.archive().sqlState()), locked.archive().sqlState());
				other.rollback();
				assertEquals("public", schemaOf(connection, "events_p202608"));

				PartitionParentApplyResult second = run(dataSource, policy);
				assertEquals(PartitionExpiryResult.Status.APPLIED, second.archive().status(),
						second.archive().message());
				assertEquals("archive", schemaOf(connection, "events_p202608"));
				assertEquals("archive", schemaOf(connection, "events_p202608_pkey"));
				assertEquals("1", query(connection, "SELECT count(*) FROM archive.events_p202608"));
				assertEquals(PartitionExpiryResult.Status.NO_CHANGE, second.drop().status(), second.drop().message());

				age();
				PartitionParentApplyResult third = run(dataSource, policy);
				assertEquals(PartitionExpiryResult.Status.APPLIED, third.drop().status(), third.drop().message());
				assertEquals(null, schemaOf(connection, "events_p202608"));

				// rows of new partitions are moved out of the default partition
				createTableWithDefaultRows(sql, "moves");
				File moves = movePolicy("moves");
				// a writer of the default partition holds ROW EXCLUSIVE: the move waits and fails
				holder.execute("INSERT INTO public.moves (created) VALUES ('2030-01-01')");
				PartitionParentApplyResult waiting = move(dataSource, moves, true);
				assertEquals(PartitionParentApplyResult.Status.FAILED, waiting.status(), waiting.message());
				assertEquals(FailureKind.LOCK_TIMEOUT, waiting.failureKind(), waiting.message());
				other.rollback();
				assertEquals("4", query(connection, "SELECT count(*) FROM public.moves_default"));
				PartitionParentApplyResult moved = move(dataSource, moves, false);
				assertEquals(PartitionParentApplyResult.Status.APPLIED, moved.status(), moved.message());
				assertEquals(3L, moved.movedRows().values().stream().mapToLong(Long::longValue).sum());
				assertEquals("1", query(connection, "SELECT count(*) FROM public.moves_default"));
				assertEquals("4", query(connection, "SELECT count(*) FROM public.moves"));
			}
		}
	}

	@Test
	void doesNotArchiveWithoutTableLocks() throws Exception {
		try (GenericContainer<?> container = cluster(DDL_FLAG)) {
			PGSimpleDataSource dataSource = start(container);
			try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
				createTable(sql, "events");
				File policy = policy("events");
				PartitionParentApplyResult first = run(dataSource, policy);
				assertEquals(PartitionExpiryResult.Status.APPLIED, first.expiry().status(), first.expiry().message());
				PartitionParentApplyResult second = runFailing(dataSource, policy);
				assertEquals(PartitionExpiryResult.Status.FAILED, second.archive().status());
				assertEquals("0A000", second.archive().sqlState());
				assertTrue(second.archive().message().contains("enable_object_locking_for_table_locks"),
						second.archive().message());
				assertEquals("public", schemaOf(connection, "events_p202608"));

				// the lock of the move needs table-level locks too: it fails and changes nothing
				createTableWithDefaultRows(sql, "moves");
				PartitionParentApplyResult moved = move(dataSource, movePolicy("moves"), true);
				assertEquals(PartitionParentApplyResult.Status.FAILED, moved.status(), moved.message());
				assertEquals("0A000", moved.sqlState(), moved.message());
				assertEquals("4", query(connection, "SELECT count(*) FROM public.moves_default"));
				assertEquals(null, schemaOf(connection, "moves_p" + java.time.format.DateTimeFormatter.ofPattern("yyyyMM")
						.format(LocalDate.now(ZoneId.of("Asia/Tokyo")))));
			}
		}
	}

	@Test
	void changesNothingWithoutTransactionalDdl() throws Exception {
		try (GenericContainer<?> container = cluster()) {
			PGSimpleDataSource dataSource = start(container);
			try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
				String setting = query(connection, "SELECT current_setting('yb_ddl_transaction_block_enabled', true)");
				System.out.println("yb_ddl_transaction_block_enabled by default: " + setting);
				org.junit.jupiter.api.Assumptions.assumeFalse("on".equals(setting),
						"transactional DDL is on by default in " + IMAGE);
				createTable(sql, "events");
				File policy = policy("events");
				// a plan is still made
				PlanPartitionMaintenanceCommand plan = new PlanPartitionMaintenanceCommand();
				plan.setDataSource(dataSource);
				plan.setPolicyFile(policy);
				plan.setRunDirectory(directory.resolve("runs").toFile());
				plan.setOutputFile(directory.resolve("plan.json").toFile());
				plan.run();
				String json = Files.readString(directory.resolve("plan.json"), StandardCharsets.UTF_8);
				assertTrue(json.contains("events_p202608"), json);
				PartitionParentApplyResult result = runFailing(dataSource, policy);
				assertEquals(PartitionParentApplyResult.Status.NOT_APPLIED, result.status());
				assertTrue(result.message().contains("yb_ddl_transaction_block_enabled"), result.message());
				assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, result.expiry().status());
				assertEquals("true", partitionOf(connection, "events_p202608"));
				assertFalse(result.executedSql().iterator().hasNext());
			}
		}
	}
}
