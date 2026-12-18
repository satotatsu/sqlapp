/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult.Status;
import com.sqlapp.data.db.partition.PartitionPlanIssue;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.exceptions.CommandException;

/**
 * HOUR and YEAR intervals through the plan and apply commands on PostgreSQL.
 * See {@code docs/development/partition-intervals.md}. A test that starts in
 * the last seconds of an hour waits for the next hour, so that the plan and the
 * apply see the same current hour.
 */
class PostgresPartitionIntervalTest {

	private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyyMMddHH");

	@TempDir
	Path directory;

	private static PostgreSQLContainer container(String image) {
		return new PostgreSQLContainer(image).withDatabaseName("sqlapp_intervals").withUsername("sqlapp_test")
				.withPassword(UUID.randomUUID().toString()).withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))));
	}

	private static PGSimpleDataSource dataSource(PostgreSQLContainer db) {
		PGSimpleDataSource dataSource = new PGSimpleDataSource();
		dataSource.setUrl(db.getJdbcUrl());
		dataSource.setUser(db.getUsername());
		dataSource.setPassword(db.getPassword());
		return dataSource;
	}

	private static void awayFromTheEndOfTheHour() throws InterruptedException {
		ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
		long left = Duration.between(now, now.truncatedTo(ChronoUnit.HOURS).plusHours(1)).toMillis();
		if (left < 90_000) {
			Thread.sleep(left + 1000);
		}
	}

	private File policy(String id, String body) throws Exception {
		Path file = directory.resolve("policies-" + id + ".yaml");
		Files.writeString(file, "policies:\n  - id: " + id + "\n" + body.indent(4), StandardCharsets.UTF_8);
		return file.toFile();
	}

	private PartitionPolicyResult plan(PGSimpleDataSource dataSource, File policy, boolean failing) {
		PlanPartitionMaintenanceCommand command = new PlanPartitionMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policy);
		command.setRunDirectory(directory.resolve("runs").toFile());
		if (failing) {
			assertThrows(CommandException.class, command::run);
		} else {
			command.run();
		}
		return command.getResult().results().getFirst();
	}

	private PartitionParentApplyResult apply(PGSimpleDataSource dataSource, File policy) {
		ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policy);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.setAllowDefaultRowMove(true);
		command.setAllowedExpiryOperations(Set.of(PartitionExpiry.Action.DETACH));
		command.setLockTimeout(Duration.ofMillis(500));
		command.run();
		return command.getResult().results().getFirst();
	}

	private static void execute(Connection connection, String... statements) throws SQLException {
		try (Statement sql = connection.createStatement()) {
			for (String statement : statements) {
				sql.execute(statement);
			}
		}
	}

	private static long count(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private static boolean attached(Connection connection, String table) throws SQLException {
		return count(connection, "SELECT count(*) FROM pg_inherits WHERE inhrelid = '" + table + "'::regclass") > 0;
	}

	private static boolean hasIssue(PartitionPolicyResult result, PartitionPlanIssue.Code code) {
		return result.issues().stream().anyMatch(i -> i.code() == code);
	}

	private static String text(LocalDateTime time) {
		return "'" + time.toString().replace('T', ' ') + "'";
	}

	/**
	 * Hours of a {@code timestamptz} column in UTC: creation, the hourly expiry
	 * and a second run with no change; a zone with daylight saving time is
	 * refused.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void maintainsHoursOfAnInstant(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			awayFromTheEndOfTheHour();
			try (Connection connection = dataSource.getConnection()) {
				ZonedDateTime hour = ZonedDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.HOURS);
				ZonedDateTime old = hour.minusHours(30);
				execute(connection, "CREATE TABLE hits (id int, created timestamptz) PARTITION BY RANGE (created)",
						"CREATE TABLE hits_old PARTITION OF hits FOR VALUES FROM ('" + old.toOffsetDateTime()
								+ "') TO ('" + old.plusHours(1).toOffsetDateTime() + "')");
				File policy = policy("hits", """
						table: public.hits
						interval: HOUR
						timeZone: UTC
						ahead: 2
						retention:
						  hours: 24
						expiry:
						  action: DETACH
						  mode: NORMAL
						""");
				PartitionPolicyResult planned = plan(dataSource, policy, false);
				assertEquals(3, planned.plan().creates().size(), planned.issues().toString());
				assertEquals("hits_p" + HOUR.format(hour), planned.plan().creates().get(0).name());
				PartitionParentApplyResult result = apply(dataSource, policy);
				assertEquals(Status.APPLIED, result.status(), result.message());
				assertEquals(3, count(connection,
						"SELECT count(*) FROM pg_inherits WHERE inhparent = 'hits'::regclass"));
				assertTrue(!attached(connection, "hits_old"));
				execute(connection, "INSERT INTO hits VALUES (1, '"
						+ hour.plusHours(1).minusNanos(1000).toOffsetDateTime() + "')");
				assertEquals(1, count(connection, "SELECT count(*) FROM hits_p" + HOUR.format(hour)));
				assertEquals(Status.NO_CHANGE, apply(dataSource, policy).status());

				execute(connection, "CREATE TABLE ny (id int, created timestamptz) PARTITION BY RANGE (created)");
				PartitionPolicyResult ny = plan(dataSource, policy("ny", """
						table: public.ny
						interval: HOUR
						timeZone: America/New_York
						"""), true);
				assertTrue(hasIssue(ny, PartitionPlanIssue.Code.TIME_ZONE_NOT_FIXED), ny.issues().toString());
			}
		}
	}

	/**
	 * Hours of a {@code timestamp} column and of {@code date_trunc('hour', ...)}:
	 * rows of the default partition at the start and the last microsecond of an
	 * hour are moved.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:11.22-bullseye", "postgres:18.4" })
	void movesDefaultRowsOfHours(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			awayFromTheEndOfTheHour();
			try (Connection connection = dataSource.getConnection()) {
				LocalDateTime hour = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.HOURS);
				for (String table : new String[] { "plain", "truncated" }) {
					String key = table.equals("plain") ? "created" : "date_trunc('hour', created)";
					execute(connection,
							"CREATE TABLE " + table + " (id int, created timestamp) PARTITION BY RANGE (" + key + ")",
							"CREATE TABLE " + table + "_default PARTITION OF " + table + " DEFAULT",
							"INSERT INTO " + table + " VALUES (1, " + text(hour) + "), (2, "
									+ text(hour.plusHours(1).minusNanos(1000)) + "), (3, " + text(hour.plusHours(1))
									+ "), (4, " + text(hour.minusNanos(1000)) + ")");
					File policy = policy(table, """
							table: public.%s
							interval: HOUR
							timeZone: UTC
							ahead: 1
							defaultPartition:
							  moveRows: true
							  maxRows: 10
							""".formatted(table));
					PartitionParentApplyResult result = apply(dataSource, policy);
					assertEquals(Status.APPLIED, result.status(), table + ": " + result.message());
					assertEquals(2, count(connection, "SELECT count(*) FROM " + table + "_p" + HOUR.format(hour)));
					assertEquals(1, count(connection,
							"SELECT count(*) FROM " + table + "_p" + HOUR.format(hour.plusHours(1))));
					assertEquals(1, count(connection, "SELECT count(*) FROM " + table + "_default WHERE id = 4"));
				}
			}
		}
	}

	/**
	 * Fiscal years from April on a {@code date} column with a yearly expiry, and
	 * calendar years of {@code date_trunc('year', ...)}.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void maintainsYears(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				LocalDate today = LocalDate.now(ZoneOffset.ofHours(9));
				int fiscal = today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1;
				LocalDate start = LocalDate.of(fiscal, 4, 1);
				execute(connection, "CREATE TABLE ledger (id int, booked date) PARTITION BY RANGE (booked)",
						"CREATE TABLE ledger_p" + (fiscal - 5) + " PARTITION OF ledger FOR VALUES FROM ('"
								+ start.minusYears(5) + "') TO ('" + start.minusYears(4) + "')");
				File policy = policy("ledger", """
						table: public.ledger
						interval: YEAR
						yearStartMonth: 4
						timeZone: Asia/Tokyo
						ahead: 1
						retention:
						  years: 3
						expiry:
						  action: DETACH
						  mode: NORMAL
						""");
				PartitionParentApplyResult result = apply(dataSource, policy);
				assertEquals(Status.APPLIED, result.status(), result.message());
				execute(connection, "INSERT INTO ledger VALUES (1, '" + start + "'), (2, '" + start.plusYears(1).minusDays(1)
						+ "'), (3, '" + start.plusYears(1) + "')");
				assertEquals(2, count(connection, "SELECT count(*) FROM ledger_p" + fiscal));
				assertEquals(1, count(connection, "SELECT count(*) FROM ledger_p" + (fiscal + 1)));
				assertTrue(!attached(connection, "ledger_p" + (fiscal - 5)));
				assertEquals(Status.NO_CHANGE, apply(dataSource, policy).status());

				execute(connection, "CREATE TABLE archive (id int, created timestamp)"
						+ " PARTITION BY RANGE (date_trunc('year', created))");
				File yearly = policy("archive", """
						table: public.archive
						interval: YEAR
						timeZone: Asia/Tokyo
						ahead: 1
						""");
				assertEquals(Status.APPLIED, apply(dataSource, yearly).status());
				int year = today.getYear();
				execute(connection, "INSERT INTO archive VALUES (1, '" + year + "-12-31 23:59:59.999999')");
				assertEquals(1, count(connection, "SELECT count(*) FROM archive_p" + year));
				// a fiscal year cannot use a key truncated to calendar years
				PartitionPolicyResult fiscalKey = plan(dataSource, policy("archive2", """
						table: public.archive
						interval: YEAR
						yearStartMonth: 4
						timeZone: Asia/Tokyo
						"""), true);
				assertTrue(hasIssue(fiscalKey, PartitionPlanIssue.Code.KEY_UNIT_MISMATCH),
						fiscalKey.issues().toString());
			}
		}
	}

	/** Hours of the 3-argument {@code date_trunc} on PostgreSQL 16 and later. */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:16", "postgres:18.4" })
	void maintainsHoursOfTheZonedForm(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			awayFromTheEndOfTheHour();
			try (Connection connection = dataSource.getConnection()) {
				ZonedDateTime hour = ZonedDateTime.now(ZoneOffset.ofHours(9)).truncatedTo(ChronoUnit.HOURS);
				execute(connection, "CREATE TABLE zoned (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('hour', created, 'Asia/Tokyo'))");
				File policy = policy("zoned", """
						table: public.zoned
						interval: HOUR
						timeZone: Asia/Tokyo
						ahead: 1
						""");
				PartitionParentApplyResult result = apply(dataSource, policy);
				assertEquals(Status.APPLIED, result.status(), result.message());
				execute(connection, "INSERT INTO zoned VALUES (1, '" + hour.toOffsetDateTime() + "'), (2, '"
						+ hour.plusHours(1).minusNanos(1000).toOffsetDateTime() + "')");
				assertEquals(2, count(connection, "SELECT count(*) FROM zoned_p" + HOUR.format(hour)));
				assertEquals(Status.NO_CHANGE, apply(dataSource, policy).status());
			}
		}
	}
}
