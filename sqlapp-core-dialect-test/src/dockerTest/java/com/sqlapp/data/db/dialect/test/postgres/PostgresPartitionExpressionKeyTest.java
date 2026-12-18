/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.postgres;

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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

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
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult.Status;
import com.sqlapp.data.db.partition.PartitionPlanIssue;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.exceptions.CommandException;

/**
 * Partition maintenance of tables partitioned by one expression, through the
 * plan and apply commands, on PostgreSQL. See
 * {@code docs/development/partition-expression-keys.md}.
 */
class PostgresPartitionExpressionKeyTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

	@TempDir
	Path directory;

	private static PostgreSQLContainer container(String image) {
		return new PostgreSQLContainer(image).withDatabaseName("sqlapp_expression_keys").withUsername("sqlapp_test")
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

	private File policy(String table, String interval, String more) throws Exception {
		return policy(table, interval, "Asia/Tokyo", more);
	}

	private File policy(String table, String interval, String zone, String more) throws Exception {
		Path file = directory.resolve("policies-" + table + ".yaml");
		Files.writeString(file, """
				policies:
				  - id: %s
				    table: public.%s
				    interval: %s
				    timeZone: %s
				%s""".formatted(table, table, interval, zone, more.indent(4)), StandardCharsets.UTF_8);
		return file.toFile();
	}

	private static final String MOVE = """
			defaultPartition:
			  moveRows: true
			  maxRows: 10
			""";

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
		return apply(dataSource, policy, Clock.systemUTC(), Set.of(PartitionExpiry.Action.DETACH));
	}

	private PartitionParentApplyResult apply(PGSimpleDataSource dataSource, File policy, Clock clock,
			Set<PartitionExpiry.Action> allowed) {
		ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policy);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.setAllowDefaultRowMove(true);
		command.setAllowedExpiryOperations(allowed);
		command.setLockTimeout(Duration.ofMillis(500));
		command.setStatementTimeout(Duration.ofSeconds(10));
		command.setClock(clock);
		try {
			command.run();
		} catch (CommandException e) {
			// the result is still read below
		}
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

	private static String text(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getString(1);
		}
	}

	private static boolean hasIssue(PartitionPolicyResult result, PartitionPlanIssue.Code code) {
		return result.issues().stream().anyMatch(i -> i.code() == code);
	}

	private static String micro(LocalDateTime time) {
		return "'" + time.toString().replace('T', ' ') + "'";
	}

	/**
	 * {@code date_trunc('month', created)} on a {@code timestamp} column: the
	 * plan, the move of the default rows with the key expression, a second run
	 * with no change, a user {@code date_trunc} first in {@code search_path}
	 * and a misaligned existing partition.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void maintainsAMonthOfATimestamp(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				boolean defaults = connection.getMetaData().getDatabaseMajorVersion() >= 11;
				LocalDate month = LocalDate.now(TOKYO).withDayOfMonth(1);
				LocalDateTime start = month.atStartOfDay();
				execute(connection, "CREATE TABLE events (id int, created timestamp)"
						+ " PARTITION BY RANGE (date_trunc('month', created))");
				// a user date_trunc first in search_path changes nothing that sqlapp runs
				execute(connection,
						"CREATE FUNCTION public.date_trunc(text, timestamp) RETURNS timestamp"
								+ " LANGUAGE plpgsql IMMUTABLE AS 'BEGIN RETURN $2; END'",
						"ALTER ROLE sqlapp_test SET search_path = public, pg_catalog");
				if (defaults) {
					execute(connection, "CREATE TABLE events_default PARTITION OF events DEFAULT",
							"INSERT INTO events VALUES (1, " + micro(start) + "), (2, "
									+ micro(start.plusMonths(1).minusNanos(1000)) + "), (3, "
									+ micro(start.plusMonths(1)) + "), (4, " + micro(start.plusYears(2)) + ")");
				}
				File policy = policy("events", "MONTH", defaults ? MOVE : "");
				PartitionPolicyResult planned = plan(dataSource, policy, false);
				assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
				assertTrue(planned.plan().key().isExpression());
				assertEquals(2, planned.plan().creates().size());
				if (defaults) {
					assertEquals(2, planned.plan().creates().get(0).defaultRowMove().rows());
					assertEquals(1, planned.plan().creates().get(1).defaultRowMove().rows());
				}
				PartitionParentApplyResult result = apply(dataSource, policy);
				assertEquals(Status.APPLIED, result.status(), result.message());
				String current = "events_p" + MONTH.format(month);
				String next = "events_p" + MONTH.format(month.plusMonths(1));
				assertEquals("FOR VALUES FROM ('" + start.toString().replace('T', ' ') + ":00') TO ('"
						+ start.plusMonths(1).toString().replace('T', ' ') + ":00')",
						text(connection, "SELECT pg_get_expr(relpartbound, oid) FROM pg_class WHERE relname = '"
								+ current + "'"));
				if (defaults) {
					assertEquals(2, count(connection, "SELECT count(*) FROM " + current));
					assertEquals(1, count(connection, "SELECT count(*) FROM " + next));
					assertEquals(1, count(connection, "SELECT count(*) FROM events_default"));
				}
				PartitionParentApplyResult again = apply(dataSource, policy);
				assertEquals(Status.NO_CHANGE, again.status(), again.message());

				// a key created with the user date_trunc is not recognized
				try (Connection user = dataSource.getConnection()) {
					execute(user, "CREATE TABLE others (id int, created timestamp)"
							+ " PARTITION BY RANGE (date_trunc('month', created))");
				}
				PartitionPolicyResult other = plan(dataSource, policy("others", "MONTH", ""), true);
				assertTrue(hasIssue(other, PartitionPlanIssue.Code.UNSUPPORTED_KEY), other.issues().toString());

				// a partition not at the start of a month stops the table
				execute(connection, "CREATE TABLE odd (id int, created timestamp)"
						+ " PARTITION BY RANGE (pg_catalog.date_trunc('month', created))",
						"CREATE TABLE odd_x PARTITION OF odd FOR VALUES FROM (" + micro(start.plusSeconds(1))
								+ ") TO (" + micro(start.plusMonths(1)) + ")");
				PartitionPolicyResult odd = plan(dataSource, policy("odd", "MONTH", ""), true);
				assertTrue(hasIssue(odd, PartitionPlanIssue.Code.BOUND_NOT_ALIGNED), odd.issues().toString());

				// a policy by day on a key by month
				PartitionPolicyResult daily = plan(dataSource, policy("events", "DAY", ""), true);
				assertTrue(hasIssue(daily, PartitionPlanIssue.Code.KEY_UNIT_MISMATCH), daily.issues().toString());
			}
		}
	}

	/**
	 * The condition that counts and moves rows: the last microsecond of a month,
	 * 29 February and a year end.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:11.22-bullseye", "postgres:18.4" })
	void theKeyConditionKeepsTheEdgesOfMonths(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				execute(connection, "CREATE TABLE edges (id int, created timestamp)"
						+ " PARTITION BY RANGE (date_trunc('month', created))",
						"CREATE TABLE edges_default PARTITION OF edges DEFAULT",
						"INSERT INTO edges VALUES (1, '2028-02-29 23:59:59.999999'), (2, '2028-03-01 00:00:00'),"
								+ " (3, '2026-12-31 23:59:59.999999'), (4, '2027-01-01 00:00:00'), (5, NULL)");
				PartitionKey key = new PartitionKey(PartitionKey.Kind.EXPRESSION, "created", null,
						LocalDateTime.class, "date_trunc", PartitionInterval.MONTH, null, "timestamp_ops");
				PostgresPartitionDdlFactory factory = new PostgresPartitionDdlFactory(DialectHolder.postgreSQL110);
				Table table = new Table("edges_default");
				table.setSchemaName("public");
				String sql = factory.countRows(table, key,
						List.of(month(2028, 2), month(2028, 3), month(2026, 12), month(2027, 1)), 10);
				try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
					rs.next();
					for (int i = 1; i <= 4; i++) {
						assertEquals(1, rs.getLong(i), sql);
					}
				}
			}
		}
	}

	private static PartitionBound month(int year, int month) {
		LocalDateTime start = LocalDateTime.of(year, month, 1, 0, 0);
		return PartitionBound.range(List.of(PartitionBoundValue.of("x", start)),
				List.of(PartitionBoundValue.of("x", start.plusMonths(1))), null);
	}

	/**
	 * {@code date_trunc('day', created AT TIME ZONE 'Asia/Tokyo')} on a
	 * {@code timestamptz} column, with rows on both sides of midnight in Tokyo.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:11.22-bullseye", "postgres:18.4" })
	void maintainsADayAtATimeZone(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				LocalDate today = LocalDate.now(TOKYO);
				ZonedDateTime midnight = today.atStartOfDay(TOKYO);
				execute(connection, "CREATE TABLE visits (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('day', created AT TIME ZONE 'Asia/Tokyo'))",
						"CREATE TABLE visits_default PARTITION OF visits DEFAULT",
						"INSERT INTO visits VALUES (1, '" + midnight.minusNanos(1000).toOffsetDateTime() + "'),"
								+ " (2, '" + midnight.toOffsetDateTime() + "'), (3, '"
								+ midnight.plusDays(1).minusNanos(1000).toOffsetDateTime() + "'), (4, '"
								+ midnight.plusDays(1).toOffsetDateTime() + "')");
				File policy = policy("visits", "DAY", MOVE);
				PartitionPolicyResult planned = plan(dataSource, policy, false);
				assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
				PartitionParentApplyResult result = apply(dataSource, policy);
				assertEquals(Status.APPLIED, result.status(), result.message());
				assertEquals(2, count(connection, "SELECT count(*) FROM visits_p" + DAY.format(today)));
				assertEquals(1, count(connection, "SELECT count(*) FROM visits_p" + DAY.format(today.plusDays(1))));
				// the last microsecond of yesterday in Tokyo stays in the default partition
				assertEquals(1, count(connection, "SELECT count(*) FROM visits_default WHERE id = 1"));
				assertEquals(Status.NO_CHANGE, apply(dataSource, policy).status());
				// another zone in the key than in the policy
				execute(connection, "CREATE TABLE ny (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('day', created AT TIME ZONE 'America/New_York'))");
				PartitionPolicyResult ny = plan(dataSource, policy("ny", "DAY", ""), true);
				assertTrue(hasIssue(ny, PartitionPlanIssue.Code.KEY_TIME_ZONE_MISMATCH), ny.issues().toString());
				// an offset is not a zone
				execute(connection, "CREATE TABLE offsets (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('day', created AT TIME ZONE '+09'))");
				PartitionPolicyResult offsets = plan(dataSource, policy("offsets", "DAY", ""), true);
				assertTrue(hasIssue(offsets, PartitionPlanIssue.Code.UNSUPPORTED_KEY), offsets.issues().toString());
			}
		}
	}

	/** PostgreSQL 15 cannot create a key of the 3-argument form. */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:15" })
	void theZonedFormIsRejectedByPostgreSql15(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			try (Connection connection = dataSource(db).getConnection()) {
				SQLException e = assertThrows(SQLException.class, () -> execute(connection,
						"CREATE TABLE zoned (id int, created timestamptz)"
								+ " PARTITION BY RANGE (date_trunc('month', created, 'Asia/Tokyo'))"));
				assertTrue(e.getMessage().contains("IMMUTABLE"), e.getMessage());
			}
		}
	}

	/**
	 * {@code date_trunc('month', created, 'Asia/Tokyo')} on PostgreSQL 16 and
	 * later: bounds and the retention boundary computed by the database, the
	 * move of default rows and the detach of an expired partition.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:16", "postgres:18.4" })
	void maintainsTheZonedFormFrom16(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				LocalDate month = LocalDate.now(TOKYO).withDayOfMonth(1);
				ZonedDateTime start = month.atStartOfDay(TOKYO);
				ZonedDateTime old = start.minusMonths(6);
				execute(connection, "CREATE TABLE sales (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('month', created, 'Asia/Tokyo'))",
						"CREATE TABLE sales_old PARTITION OF sales FOR VALUES FROM ('" + old.toOffsetDateTime()
								+ "') TO ('" + old.plusMonths(1).toOffsetDateTime() + "')",
						"CREATE TABLE sales_default PARTITION OF sales DEFAULT",
						"INSERT INTO sales VALUES (1, '" + start.minusNanos(1000).toOffsetDateTime() + "'), (2, '"
								+ start.toOffsetDateTime() + "'), (3, '" + start.plusMonths(1).toOffsetDateTime()
								+ "')");
				File policy = policy("sales", "MONTH", MOVE + """
						retention:
						  months: 3
						expiry:
						  action: DETACH
						  mode: NORMAL
						""");
				PartitionPolicyResult planned = plan(dataSource, policy, false);
				assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
				assertEquals(start.toInstant(),
						((java.time.OffsetDateTime) planned.plan().creates().get(0).bound().lower().get(0).value())
								.toInstant());
				assertEquals(ZoneOffset.UTC,
						((java.time.OffsetDateTime) planned.plan().retentionBoundary().value()).getOffset());
				assertEquals(List.of("sales_old"),
						planned.plan().expired().stream().map(p -> p.name()).toList());
				PartitionParentApplyResult result = apply(dataSource, policy);
				assertEquals(Status.APPLIED, result.status(), result.message());
				String current = "sales_p" + MONTH.format(month);
				assertEquals(1, count(connection, "SELECT count(*) FROM " + current + " WHERE id = 2"));
				assertEquals(1, count(connection, "SELECT count(*) FROM sales_p" + MONTH.format(month.plusMonths(1))));
				assertEquals(1, count(connection, "SELECT count(*) FROM sales_default WHERE id = 1"));
				assertFalse(count(connection,
						"SELECT count(*) FROM pg_inherits WHERE inhrelid = 'sales_old'::regclass") > 0);
				assertEquals(Status.NO_CHANGE, apply(dataSource, policy).status());
				// a bound not at a month start in Tokyo stops the table
				execute(connection, "CREATE TABLE skew (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('month', created, 'Asia/Tokyo'))",
						"CREATE TABLE skew_x PARTITION OF skew FOR VALUES FROM ('"
								+ start.withZoneSameLocal(ZoneOffset.UTC).toOffsetDateTime() + "') TO ('"
								+ start.plusMonths(1).toOffsetDateTime() + "')");
				PartitionPolicyResult skew = plan(dataSource, policy("skew", "MONTH", ""), true);
				assertTrue(hasIssue(skew, PartitionPlanIssue.Code.BOUND_NOT_ALIGNED), skew.issues().toString());
			}
		}
	}

	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

	/** Rows around the start and the end of 2027-03-14 and 2027-11-07 in New York. */
	private static void insertAroundDstDays(Connection connection, String table) throws SQLException {
		execute(connection, "INSERT INTO " + table + " VALUES"
				// 2027-03-14: 23 hours; 00:00 EST is 05:00Z, the next midnight (EDT) is 04:00Z
				+ " (1, '2027-03-14T04:59:59.999999Z'), (2, '2027-03-14T05:00:00Z'),"
				+ " (3, '2027-03-14T06:59:59.999999Z'), (4, '2027-03-14T07:00:00Z'),"
				+ " (5, '2027-03-15T03:59:59.999999Z'), (6, '2027-03-15T04:00:00Z'),"
				// 2027-11-07: 25 hours; 00:00 EDT is 04:00Z, the next midnight (EST) is 05:00Z
				+ " (11, '2027-11-07T03:59:59.999999Z'), (12, '2027-11-07T04:00:00Z'),"
				+ " (13, '2027-11-07T05:30:00Z'), (14, '2027-11-07T06:30:00Z'),"
				+ " (15, '2027-11-08T04:59:59.999999Z'), (16, '2027-11-08T05:00:00Z')");
	}

	/** Runs at noon in New York of the day before each DST day and checks the rows of the DST day. */
	private void maintainsDstDays(PGSimpleDataSource dataSource, Connection connection, String table)
			throws Exception {
		File policy = policy(table, "DAY", "America/New_York", MOVE + "ahead: 2\n");
		for (LocalDate day : List.of(LocalDate.of(2027, 3, 14), LocalDate.of(2027, 11, 7))) {
			Instant noon = day.minusDays(1).atTime(12, 0).atZone(NEW_YORK).toInstant();
			PartitionParentApplyResult result = apply(dataSource, policy, Clock.fixed(noon, ZoneOffset.UTC),
					Set.of());
			assertEquals(Status.APPLIED, result.status(), result.message());
			int first = day.getMonthValue() == 3 ? 0 : 10;
			// the DST day holds its first to its last microsecond, whatever its length
			assertEquals(List.of(first + 2L, first + 3L, first + 4L, first + 5L), ids(connection,
					"SELECT id FROM " + table + "_p" + DAY.format(day) + " ORDER BY id"));
			assertEquals(List.of(first + 6L),
					ids(connection, "SELECT id FROM " + table + "_p" + DAY.format(day.plusDays(1)) + " ORDER BY id"));
			assertEquals(List.of(first + 1L), ids(connection, "SELECT id FROM " + table + "_p"
					+ DAY.format(day.minusDays(1)) + " ORDER BY id"));
		}
		assertEquals(0, count(connection, "SELECT count(*) FROM " + table + "_default"));
	}

	private static List<Long> ids(Connection connection, String sql) throws SQLException {
		List<Long> ids = new java.util.ArrayList<>();
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				ids.add(rs.getLong(1));
			}
		}
		return ids;
	}

	/**
	 * {@code date_trunc('day', created AT TIME ZONE 'America/New_York')}: the
	 * 23-hour and the 25-hour days of New York are kept whole.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:11.22-bullseye", "postgres:18.4" })
	void maintainsDaysOfADstZoneAtTimeZone(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				execute(connection, "CREATE TABLE ny_visits (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('day', created AT TIME ZONE 'America/New_York'))",
						"CREATE TABLE ny_visits_default PARTITION OF ny_visits DEFAULT");
				insertAroundDstDays(connection, "ny_visits");
				maintainsDstDays(dataSource, connection, "ny_visits");
				assertEquals("FOR VALUES FROM ('2027-03-14 00:00:00') TO ('2027-03-15 00:00:00')", text(connection,
						"SELECT pg_get_expr(relpartbound, oid) FROM pg_class WHERE relname = 'ny_visits_p20270314'"));
			}
		}
	}

	/**
	 * {@code date_trunc(unit, created, 'America/New_York')} from PostgreSQL 16:
	 * the bounds computed by the database follow the offsets of New York, for
	 * days and for a month that changes its offset.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:16", "postgres:18.4" })
	void maintainsADstZoneInTheZonedForm(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				execute(connection, "CREATE TABLE ny_days (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('day', created, 'America/New_York'))",
						"CREATE TABLE ny_days_default PARTITION OF ny_days DEFAULT");
				insertAroundDstDays(connection, "ny_days");
				maintainsDstDays(dataSource, connection, "ny_days");
				assertEquals(1, count(connection, "SELECT count(*) FROM pg_class WHERE relname = 'ny_days_p20270314'"
						+ " AND pg_get_expr(relpartbound, oid) = format('FOR VALUES FROM (%L) TO (%L)',"
						+ " '2027-03-14T05:00:00Z'::timestamptz, '2027-03-15T04:00:00Z'::timestamptz)"));

				execute(connection, "CREATE TABLE ny_months (id int, created timestamptz)"
						+ " PARTITION BY RANGE (date_trunc('month', created, 'America/New_York'))",
						"CREATE TABLE ny_months_default PARTITION OF ny_months DEFAULT",
						"INSERT INTO ny_months VALUES (1, '2027-03-01T04:59:59.999999Z'), (2, '2027-03-01T05:00:00Z'),"
								+ " (3, '2027-04-01T03:59:59.999999Z'), (4, '2027-04-01T04:00:00Z')");
				Instant march = LocalDate.of(2027, 3, 10).atTime(12, 0).atZone(NEW_YORK).toInstant();
				PartitionParentApplyResult months = apply(dataSource,
						policy("ny_months", "MONTH", "America/New_York", MOVE),
						Clock.fixed(march, ZoneOffset.UTC), Set.of());
				assertEquals(Status.APPLIED, months.status(), months.message());
				assertEquals(List.of(2L, 3L), ids(connection, "SELECT id FROM ny_months_p202703 ORDER BY id"));
				assertEquals(List.of(4L), ids(connection, "SELECT id FROM ny_months_p202704 ORDER BY id"));
				assertEquals(List.of(1L), ids(connection, "SELECT id FROM ny_months_default ORDER BY id"));
			}
		}
	}

	/** More rows in the default partition than {@code maxRows}: nothing is created. */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:18.4" })
	void moreDefaultRowsThanMaxRowsStopTheTable(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				LocalDateTime start = LocalDate.now(TOKYO).withDayOfMonth(1).atStartOfDay();
				execute(connection, "CREATE TABLE crowded (id int, created timestamp)"
						+ " PARTITION BY RANGE (date_trunc('month', created))",
						"CREATE TABLE crowded_default PARTITION OF crowded DEFAULT",
						"INSERT INTO crowded VALUES (1, " + micro(start) + "), (2, " + micro(start.plusDays(1))
								+ "), (3, " + micro(start.plusMonths(1).minusNanos(1000)) + ")");
				File policy = policy("crowded", "MONTH", """
						defaultPartition:
						  moveRows: true
						  maxRows: 2
						""");
				// the rows are counted with the key expression when the table is planned
				PartitionPolicyResult planned = plan(dataSource, policy, true);
				assertTrue(hasIssue(planned, PartitionPlanIssue.Code.DEFAULT_ROWS_OVER_LIMIT),
						planned.issues().toString());
				PartitionParentApplyResult result = apply(dataSource, policy);
				assertEquals(Status.NOT_APPLIED, result.status(), result.message());
				assertEquals(3, count(connection, "SELECT count(*) FROM crowded_default"));
				// only the default partition
				assertEquals(1, count(connection,
						"SELECT count(*) FROM pg_inherits WHERE inhparent = 'crowded'::regclass"));
				// exactly maxRows rows are moved
				execute(connection, "DELETE FROM crowded WHERE id = 3");
				PartitionParentApplyResult moved = apply(dataSource, policy);
				assertEquals(Status.APPLIED, moved.status(), moved.message());
				assertEquals(2, count(connection, "SELECT count(*) FROM crowded_p" + MONTH.format(start)));
			}
		}
	}

	/**
	 * {@code DETACH CONCURRENTLY} of an expired partition of an expression key,
	 * a concurrent detach interrupted by a transaction that keeps reading the
	 * table, and the {@code FINALIZE} of the next run from the records.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:14", "postgres:18.4" })
	void detachesConcurrentlyAndFinalizes(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				LocalDate month = LocalDate.now(TOKYO).withDayOfMonth(1);
				for (String table : List.of("calm", "busy")) {
					LocalDateTime old = month.minusMonths(6).atStartOfDay();
					execute(connection, "CREATE TABLE " + table + " (id int, created timestamp)"
							+ " PARTITION BY RANGE (date_trunc('month', created))",
							"CREATE TABLE " + table + "_old PARTITION OF " + table + " FOR VALUES FROM (" + micro(old)
									+ ") TO (" + micro(old.plusMonths(1)) + ")",
							"INSERT INTO " + table + " VALUES (1, " + micro(old) + ")");
				}
				String expiry = """
						retention:
						  months: 3
						expiry:
						  action: DETACH
						  mode: CONCURRENTLY
						  finalizePending: true
						""";
				Set<PartitionExpiry.Action> detach = Set.of(PartitionExpiry.Action.DETACH);
				PartitionParentApplyResult calm = apply(dataSource, policy("calm", "MONTH", expiry),
						Clock.systemUTC(), detach);
				assertEquals(Status.APPLIED, calm.status(), calm.message());
				assertEquals(PartitionExpiryResult.Status.APPLIED, calm.expiry().status(), calm.expiry().message());
				assertEquals(0, count(connection, "SELECT count(*) FROM pg_inherits WHERE inhrelid = 'calm_old'::regclass"));

				File busy = policy("busy", "MONTH", expiry);
				// the partitions to create are made first: the creation needs a lock that the reader blocks
				PartitionParentApplyResult created = apply(dataSource, busy, Clock.systemUTC(), Set.of());
				assertEquals(PartitionExpiryResult.Status.NOT_ALLOWED, created.expiry().status(),
						created.expiry().message());
				AtomicReference<PartitionParentApplyResult> interrupted = new AtomicReference<>();
				try (Connection reader = dataSource.getConnection()) {
					reader.setAutoCommit(false);
					execute(reader, "SELECT count(*) FROM busy");
					// the reader keeps its transaction open while the detach waits for it
					interrupted.set(apply(dataSource, busy, Clock.systemUTC(), detach));
					reader.rollback();
				}
				PartitionParentApplyResult first = interrupted.get();
				assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, first.expiry().status(),
						first.expiry().message());
				assertTrue(count(connection, "SELECT count(*) FROM pg_inherits WHERE inhrelid = 'busy_old'::regclass"
						+ " AND inhdetachpending") == 1);
				// without FINALIZE allowed, nothing new starts while the detach is pending
				PartitionParentApplyResult refused = apply(dataSource, busy, Clock.systemUTC(), detach);
				assertFalse(refused.status() == Status.APPLIED, refused.message());
				PartitionParentApplyResult finished = apply(dataSource, busy, Clock.systemUTC(),
						Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.FINALIZE));
				assertEquals(PartitionExpiryResult.Status.APPLIED, finished.recovery().status(),
						finished.recovery().message());
				assertEquals(0, count(connection, "SELECT count(*) FROM pg_inherits WHERE inhrelid = 'busy_old'::regclass"));
				assertEquals(1, count(connection, "SELECT count(*) FROM busy_old"));
			}
		}
	}
}
