/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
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
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mysql.MySQLContainer;

import com.mysql.cj.jdbc.MysqlDataSource;
import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.FileRunRecorder;
import com.sqlapp.data.db.command.partition.PartitionCatalogReader;
import com.sqlapp.data.db.command.partition.PartitionPolicyFile;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionApplySupport;
import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.PartitionApplier;
import com.sqlapp.data.db.partition.PartitionApplyOptions;
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult.Status;
import com.sqlapp.data.db.partition.PartitionPlanIssue;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.exceptions.CommandException;

/**
 * Creation of MySQL RANGE partitions through the plan and apply commands. See
 * {@code docs/development/partition-mysql.md}. Runs with the real clock: the
 * tables are made around the current month in UTC.
 */
class MySqlPartitionMaintenanceTest {

	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");

	@TempDir
	Path directory;

	private static MySQLContainer main;

	private static int tables;

	@BeforeAll
	static void startMain() {
		main = container("mysql:8.4");
		main.start();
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

	private static MysqlDataSource dataSource(MySQLContainer db) {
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

	/**
	 * A table by month up to the start of {@code upTo}, with the months from
	 * {@code from}, and a partition up to MAXVALUE when {@code maxValue}. The key
	 * is {@code key} on a column {@code created} of {@code type}.
	 */
	private static String createTable(Connection connection, String type, String key, LocalDate from, LocalDate upTo,
			boolean maxValue) throws SQLException {
		String table = "orders" + (++tables);
		boolean columns = key.equals("created");
		List<String> partitions = new ArrayList<>();
		for (LocalDate month = from; month.isBefore(upTo); month = month.plusMonths(1)) {
			partitions.add("PARTITION " + partition(table, month) + " VALUES LESS THAN ("
					+ bound(key, month.plusMonths(1)) + ")");
		}
		if (maxValue) {
			partitions.add("PARTITION pmax VALUES LESS THAN (MAXVALUE)");
		}
		try (Statement sql = connection.createStatement()) {
			sql.execute("CREATE TABLE " + table + " (id bigint NOT NULL AUTO_INCREMENT, created " + type
					+ " NOT NULL, note varchar(10), PRIMARY KEY (id, created)) PARTITION BY RANGE "
					+ (columns ? "COLUMNS(created)" : "(" + key + ")") + " (" + String.join(", ", partitions) + ")");
		}
		return table;
	}

	/** The bound MySQL computes for the start of a month. */
	private static String bound(String key, LocalDate month) {
		return key.equals("created") ? "'" + month + "'" : key.replace("created", "'" + month + "'");
	}

	private File policy(String table, String interval, int ahead, String extra) throws Exception {
		Path file = directory.resolve("policies-" + table + ".yaml");
		Files.writeString(file, """
				policies:
				  - id: %s
				    table: test.%s
				    interval: %s
				    timeZone: UTC
				    ahead: %d
				%s""".formatted(table, table, interval, ahead, extra.indent(4)), StandardCharsets.UTF_8);
		return file.toFile();
	}

	private ApplyPartitionMaintenanceCommand apply(MysqlDataSource dataSource, File policy, boolean allow) {
		ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policy);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.setAllowDefaultRowMove(allow);
		command.setLockTimeout(Duration.ofMillis(500));
		return command;
	}

	private PartitionParentApplyResult run(MysqlDataSource dataSource, File policy, boolean allow) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy, allow);
		command.run();
		return command.getResult().results().getFirst();
	}

	private PartitionParentApplyResult runFailing(MysqlDataSource dataSource, File policy, boolean allow) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy, allow);
		assertThrows(CommandException.class, command::run);
		return command.getResult().results().getFirst();
	}

	private PartitionPolicyResult plan(MysqlDataSource dataSource, File policy, boolean failing) {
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

	private static long count(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private static boolean hasIssue(PartitionPolicyResult result, PartitionPlanIssue.Code code) {
		return result.issues().stream().anyMatch(i -> i.code() == code);
	}

	private static List<String> months(String table, LocalDate from, int count) {
		List<String> names = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			names.add(partition(table, from.plusMonths(i)));
		}
		return names;
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:8.0", "mysql:8.4", "mysql:9" })
	void addsPartitionsAboveTheHighestBound(String image) throws Exception {
		try (MySQLContainer db = container(image)) {
			db.start();
			MysqlDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection()) {
				LocalDate month = thisMonth();
				String table = createTable(connection, "date", "created", month.minusMonths(2), month.plusMonths(1),
						false);
				File policy = policy(table, "MONTH", 3, "");
				PartitionPolicyResult planned = plan(dataSource, policy, false);
				assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
				PartitionParentApplyResult result = run(dataSource, policy, false);
				assertEquals(Status.APPLIED, result.status(), result.message());
				List<String> expected = months(table, month.minusMonths(2), 6);
				assertEquals(expected, partitions(connection, table));
				assertTrue(result.executedSql().stream().allMatch(s -> s.contains("ALGORITHM=INPLACE, LOCK=NONE")),
						result.executedSql().toString());
				// the new partitions take rows
				try (Statement sql = connection.createStatement()) {
					sql.execute("INSERT INTO " + table + " (created) VALUES ('" + month.plusMonths(3) + "')");
				}
				PartitionParentApplyResult again = run(dataSource, policy, false);
				assertEquals(Status.NO_CHANGE, again.status(), again.message());
			}
		}
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "date|to_days(created)|MONTH", "datetime|to_days(created)|DAY",
			"datetime(3)|to_seconds(created)|MONTH", "datetime|created|MONTH", "date|year(created)|YEAR",
			"datetime|extract(year_month from created)|MONTH", "timestamp|unix_timestamp(created)|MONTH" })
	void keepsEachKey(String type, String key, String interval) throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection()) {
			LocalDate start = interval.equals("YEAR") ? thisMonth().withMonth(1) : thisMonth();
			String table = "orders" + (++tables);
			String bound = interval.equals("YEAR") ? bound(key, start.plusYears(1))
					: interval.equals("DAY") ? bound(key, LocalDate.now(ZoneOffset.UTC).plusDays(1))
							: bound(key, start.plusMonths(1));
			boolean columns = key.equals("created");
			try (Statement sql = connection.createStatement()) {
				sql.execute("CREATE TABLE " + table + " (id bigint NOT NULL, created " + type
						+ " NOT NULL, PRIMARY KEY (id, created)) PARTITION BY RANGE "
						+ (columns ? "COLUMNS(created)" : "(" + key + ")") + " (PARTITION " + table
						+ "_first VALUES LESS THAN (" + bound + "))");
			}
			File policy = policy(table, interval, 2, "");
			PartitionPolicyResult planned = plan(dataSource, policy, false);
			assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
			PartitionParentApplyResult result = run(dataSource, policy, false);
			assertEquals(Status.APPLIED, result.status(), result.message());
			assertEquals(3, partitions(connection, table).size(), partitions(connection, table).toString());
			// the bounds MySQL stores are those of the periods
			LocalDate last = interval.equals("YEAR") ? start.plusYears(3)
					: interval.equals("DAY") ? LocalDate.now(ZoneOffset.UTC).plusDays(3) : start.plusMonths(3);
			String expected = bound(key, last);
			if (columns && type.startsWith("datetime")) {
				// MySQL keeps the bound of a DATETIME column as written
				expected = "'" + last + " 00:00:00'";
			}
			assertEquals(1, count(connection, "SELECT COUNT(*) FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = "
					+ "'test' AND TABLE_NAME = '" + table + "' AND PARTITION_DESCRIPTION = "
					+ (columns ? "QUOTE(" + expected + ")" : expected)), result.executedSql().toString());
			assertEquals(Status.NO_CHANGE, run(dataSource, policy, false).status());
		}
	}

	@Test
	void anInstantKeyFollowsThePolicyTimeZone() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection()) {
			String table = "orders" + (++tables);
			ZoneId tokyo = ZoneId.of("Asia/Tokyo");
			LocalDate month = LocalDate.now(tokyo).withDayOfMonth(1);
			long upper = month.plusMonths(1).atStartOfDay(tokyo).toEpochSecond();
			try (Statement sql = connection.createStatement()) {
				sql.execute("CREATE TABLE " + table + " (id bigint NOT NULL, created timestamp NOT NULL,"
						+ " PRIMARY KEY (id, created)) PARTITION BY RANGE (unix_timestamp(created)) (PARTITION "
						+ partition(table, month) + " VALUES LESS THAN (" + upper + "))");
			}
			Path file = directory.resolve("policies-" + table + ".yaml");
			Files.writeString(file, """
					policies:
					  - id: %s
					    table: test.%s
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    ahead: 1
					""".formatted(table, table), StandardCharsets.UTF_8);
			PartitionParentApplyResult result = run(dataSource, file.toFile(), false);
			assertEquals(Status.APPLIED, result.status(), result.message());
			long next = month.plusMonths(2).atStartOfDay(tokyo).toEpochSecond();
			assertEquals(List.of(partition(table, month), partition(table, month.plusMonths(1))),
					partitions(connection, table));
			assertEquals(1, count(connection, "SELECT COUNT(*) FROM information_schema.PARTITIONS WHERE TABLE_NAME = '"
					+ table + "' AND PARTITION_DESCRIPTION = '" + next + "'"), result.executedSql().toString());
		}
	}

	@Test
	void createsTheMissingMonthsBelowTheCurrentOne() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection()) {
			LocalDate month = thisMonth();
			// up to the start of two months ago
			String table = createTable(connection, "date", "created", month.minusMonths(4), month.minusMonths(2),
					false);
			File policy = policy(table, "MONTH", 1, "");
			PartitionParentApplyResult result = run(dataSource, policy, false);
			assertEquals(Status.APPLIED, result.status(), result.message());
			assertEquals(months(table, month.minusMonths(4), 6), partitions(connection, table));
		}
	}

	@Test
	void splitsAnEmptyPartitionUpToMaxvalue() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection()) {
			LocalDate month = thisMonth();
			String table = createTable(connection, "date", "to_days(created)", month.minusMonths(1),
					month.plusMonths(1), true);
			File policy = policy(table, "MONTH", 2, "");
			PartitionPolicyResult planned = plan(dataSource, policy, false);
			assertTrue(hasIssue(planned, PartitionPlanIssue.Code.DEFAULT_PARTITION_PRESENT), planned.issues().toString());
			PartitionParentApplyResult result = run(dataSource, policy, false);
			assertEquals(Status.APPLIED, result.status(), result.message());
			List<String> expected = new ArrayList<>(months(table, month.minusMonths(1), 4));
			expected.add("pmax");
			assertEquals(expected, partitions(connection, table));
			assertTrue(result.executedSql().stream().allMatch(s -> s.contains("REORGANIZE PARTITION `pmax`")),
					result.executedSql().toString());
		}
	}

	@Test
	void movesRowsUpToMaxvalueOnlyWhenAllowed() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection()) {
			LocalDate month = thisMonth();
			String table = createTable(connection, "date", "created", month.minusMonths(1), month.plusMonths(1), true);
			try (Statement sql = connection.createStatement()) {
				sql.execute("INSERT INTO " + table + " (created) VALUES ('" + month.plusMonths(1) + "'), ('"
						+ month.plusMonths(1).plusDays(3) + "'), ('" + month.plusYears(2) + "')");
			}
			PartitionPolicyResult refused = plan(dataSource, policy(table, "MONTH", 1, ""), true);
			assertTrue(hasIssue(refused, PartitionPlanIssue.Code.DEFAULT_PARTITION_HAS_ROWS), refused.issues().toString());
			// every row of the partition is copied, so the limit counts them all
			PartitionPolicyResult over = plan(dataSource, policy(table, "MONTH", 1, """
					defaultPartition:
					  moveRows: true
					  maxRows: 2
					"""), true);
			assertTrue(hasIssue(over, PartitionPlanIssue.Code.DEFAULT_ROWS_OVER_LIMIT), over.issues().toString());
			File move = policy(table, "MONTH", 1, """
					defaultPartition:
					  moveRows: true
					  maxRows: 3
					""");
			PartitionParentApplyResult notAllowed = runFailing(dataSource, move, false);
			assertEquals(Status.NOT_ALLOWED, notAllowed.status(), notAllowed.message());
			PartitionParentApplyResult result = run(dataSource, move, true);
			assertEquals(Status.APPLIED, result.status(), result.message());
			assertEquals(2, count(connection, "SELECT COUNT(*) FROM " + table + " PARTITION ("
					+ partition(table, month.plusMonths(1)) + ")"));
			assertEquals(1, count(connection, "SELECT COUNT(*) FROM " + table + " PARTITION (pmax)"));
		}
	}

	@Test
	void waitsForAMetadataLockUpToTheLockTimeout() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection(); Connection reader = dataSource.getConnection()) {
			LocalDate month = thisMonth();
			String table = createTable(connection, "date", "created", month, month.plusMonths(1), false);
			reader.setAutoCommit(false);
			try (Statement sql = reader.createStatement()) {
				// an open transaction that read the table holds a shared metadata lock
				sql.executeQuery("SELECT COUNT(*) FROM " + table).close();
				PartitionParentApplyResult result = runFailing(dataSource, policy(table, "MONTH", 2, ""), false);
				assertEquals(Status.FAILED, result.status(), result.message());
				assertEquals(FailureKind.LOCK_TIMEOUT, result.failureKind(), result.message());
			} finally {
				reader.rollback();
			}
			assertEquals(List.of(partition(table, month)), partitions(connection, table));
			// the lock of the run is released
			MysqlDataSource root = dataSource(main);
			root.setUser("root");
			try (Connection rootConnection = root.getConnection()) {
				assertEquals(0, count(rootConnection, "SELECT COUNT(*) FROM performance_schema.metadata_locks "
						+ "WHERE OBJECT_TYPE = 'USER LEVEL LOCK' AND OBJECT_NAME LIKE 'sqlapp:partition:%'"));
			}
			assertEquals(Status.APPLIED, run(dataSource, policy(table, "MONTH", 2, ""), false).status());
		}
	}

	@Test
	void limitsTheDdlByTheStatementTimeout() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection(); Connection reader = dataSource.getConnection()) {
			LocalDate month = thisMonth();
			String table = createTable(connection, "date", "created", month, month.plusMonths(1), false);
			reader.setAutoCommit(false);
			try (Statement sql = reader.createStatement()) {
				sql.executeQuery("SELECT COUNT(*) FROM " + table).close();
				ApplyPartitionMaintenanceCommand command = apply(dataSource, policy(table, "MONTH", 2, ""), false);
				// the lock wait would go on for 20 seconds; the statement stops after 1
				command.setLockTimeout(Duration.ofSeconds(20));
				command.setStatementTimeout(Duration.ofSeconds(1));
				long start = System.nanoTime();
				assertThrows(CommandException.class, command::run);
				PartitionParentApplyResult result = command.getResult().results().getFirst();
				assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 15, result.message());
				assertEquals(FailureKind.STATEMENT_TIMEOUT, result.failureKind(), result.message());
			} finally {
				reader.rollback();
			}
			assertEquals(List.of(partition(table, month)), partitions(connection, table));
		}
	}

	@Test
	void plansTheDetachOfTheLowestPartitions() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection()) {
			LocalDate month = thisMonth();
			String table = createTable(connection, "date", "created", month.minusMonths(6), month.plusMonths(2),
					false);
			PartitionPolicyResult reported = plan(dataSource, policy(table, "MONTH", 1, """
					retention:
					  months: 2
					"""), false);
			assertEquals(PartitionPolicyResult.Status.NO_CHANGE, reported.status(), reported.issues().toString());
			PartitionPolicyResult expiry = plan(dataSource, policy(table, "MONTH", 1, """
					retention:
					  months: 2
					expiry:
					  action: DETACH
					  mode: NORMAL
					  maxPerRun: 2
					"""), false);
			assertEquals(PartitionPolicyResult.Status.CHANGES, expiry.status(), expiry.issues().toString());
			// the lowest partition holds every older value, and is detached first
			assertFalse(hasIssue(expiry, PartitionPlanIssue.Code.EXPIRED_NOT_AUTOMATIC), expiry.issues().toString());
			assertEquals(List.of(partition(table, month.minusMonths(6)), partition(table, month.minusMonths(5))),
					expiry.plan().detaches().stream().map(d -> d.name()).toList());
		}
	}

	@Test
	void restoresTheSessionSettings() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection()) {
			long lockWait = count(connection, "SELECT @@SESSION.lock_wait_timeout");
			MySqlPartitionApplySupport support = new MySqlPartitionApplySupport();
			support.setTimeouts(connection, Duration.ofMillis(1500), Duration.ofSeconds(30));
			assertEquals(2, count(connection, "SELECT @@SESSION.lock_wait_timeout"));
			assertEquals(30000, count(connection, "SELECT @@SESSION.max_execution_time"));
			support.runEnded(connection);
			assertEquals(lockWait, count(connection, "SELECT @@SESSION.lock_wait_timeout"));
			assertEquals(0, count(connection, "SELECT @@SESSION.max_execution_time"));
			assertFalse(lockWait == 2);
		}
	}

	@Test
	void identifiesTheTableByItsName() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		MysqlDataSource root = dataSource(main);
		root.setUser("root");
		MySqlPartitionApplySupport support = new MySqlPartitionApplySupport();
		try (Connection connection = dataSource.getConnection(); Connection rootConnection = root.getConnection()) {
			LocalDate month = thisMonth();
			String table = createTable(connection, "date", "created", month, month.plusMonths(1), false);
			// no id of a partitioned table lasts through its maintenance, with or without PROCESS
			assertEquals(0, support.resolveParent(connection, "test", table).id());
			assertEquals(0, support.resolveParent(rootConnection, "test", table).id());
			assertEquals(null, support.resolveParent(connection, "test", table + "_missing"));
		}
	}

	/**
	 * Applies with a connection proxy that injects a connection-loss error
	 * ({@code 08S01}) on the Nth {@code ALTER TABLE} statement, either after
	 * executing it ({@code executeBeforeFail = true}) or before executing it
	 * ({@code executeBeforeFail = false}).
	 */
	private PartitionParentApplyResult applyWithLostConnectionOnDdl(MysqlDataSource dataSource, File policy,
			int failOnAlterIndex, boolean executeBeforeFail) throws Exception {
		Connection real = dataSource.getConnection();
		AtomicInteger alterCount = new AtomicInteger();
		Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("createStatement") && (args == null || args.length == 0)) {
						Statement realStmt = real.createStatement();
						return Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { Statement.class }, (sProxy, sMethod, sArgs) -> {
									if (sMethod.getName().equals("execute") && sArgs != null && sArgs.length >= 1
											&& sArgs[0] instanceof String sql
											&& sql.toUpperCase(java.util.Locale.ROOT).contains("ALTER TABLE")) {
										int idx = alterCount.incrementAndGet();
										if (idx == failOnAlterIndex) {
											if (executeBeforeFail) {
												realStmt.execute(sql);
											}
											throw new SQLException("connection lost during DDL", "08S01");
										}
									}
									try {
										return sMethod.invoke(realStmt, sArgs);
									} catch (InvocationTargetException e) {
										throw e.getCause();
									}
								});
					}
					try {
						return method.invoke(real, args);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
		Dialect dialect = DialectResolver.getInstance().getDialect(real);
		List<PartitionPolicy> policies = PartitionPolicyFile.read(policy);
		PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(1), null, null, null, null,
				null, false);
		try {
			return new PartitionApplier().apply(connection, dataSource::getConnection, dialect, policies, options,
					(c, p) -> PartitionCatalogReader.read(c, dialect, p),
					new FileRunRecorder(directory.resolve("runs"))).results().getFirst();
		} finally {
			if (!real.isClosed()) {
				real.close();
			}
		}
	}

	@Test
	void verifiesPartitionsWhenConnectionIsLostDuringDdl() throws Exception {
		MysqlDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection()) {
			LocalDate month = thisMonth();

			// 1. DDL applied on server, then connection lost -> VERIFIED_APPLIED
			String applied = createTable(connection, "date", "created", month, month.plusMonths(1), false);
			PartitionParentApplyResult verifiedApplied = applyWithLostConnectionOnDdl(dataSource,
					policy(applied, "MONTH", 1, ""), 1, true);
			assertEquals(Status.VERIFIED_APPLIED, verifiedApplied.status(), verifiedApplied.message());
			assertEquals(months(applied, month, 2), partitions(connection, applied));

			// 2. Connection lost before DDL executed -> VERIFIED_NOT_APPLIED
			String notApplied = createTable(connection, "date", "created", month, month.plusMonths(1), false);
			PartitionParentApplyResult verifiedNotApplied = applyWithLostConnectionOnDdl(dataSource,
					policy(notApplied, "MONTH", 1, ""), 1, false);
			assertEquals(Status.VERIFIED_NOT_APPLIED, verifiedNotApplied.status(), verifiedNotApplied.message());
			assertEquals(months(notApplied, month, 1), partitions(connection, notApplied));

			// 3. Partial apply (1st ALTER succeeds, 2nd fails with connection loss before
			// execution) -> NEEDS_REVIEW
			String partial = createTable(connection, "date", "created", month, month.plusMonths(1), false);
			PartitionParentApplyResult needsReview = applyWithLostConnectionOnDdl(dataSource,
					policy(partial, "MONTH", 2, ""), 2, false);
			assertEquals(Status.NEEDS_REVIEW, needsReview.status(), needsReview.message());
			assertEquals(months(partial, month, 2), partitions(connection, partial));
		}
	}

	@Test
	void identifiesGroupReplicationByGroupName() throws Exception {
		String groupName = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
		try (MySQLContainer gr = new MySQLContainer("mysql:8.4")
				.withCommand("--default-time-zone=+00:00",
						"--server-id=1",
						"--gtid-mode=ON",
						"--enforce-gtid-consistency=ON",
						"--binlog-checksum=NONE",
						"--log-bin=binlog",
						"--log-replica-updates=ON")
				.withUrlParam("connectionTimeZone", "UTC")
				.withUrlParam("forceConnectionTimeZoneToSession", "true")) {
			gr.start();
			MysqlDataSource root = dataSource(gr);
			root.setUser("root");
			MySqlPartitionApplySupport support = new MySqlPartitionApplySupport();
			try (Connection conn = root.getConnection(); Statement sql = conn.createStatement()) {
				// Before Group Replication starts, identity uses @@server_uuid
				DatabaseIdentity before = support.identify(conn);
				assertTrue(before.isComplete(), before.toString());
				assertTrue(before.systemIdentifier().startsWith("mysql-server:"), before.toString());

				sql.execute("INSTALL PLUGIN group_replication SONAME 'group_replication.so'");
				sql.execute("SET GLOBAL group_replication_group_name = '" + groupName + "'");
				sql.execute("SET GLOBAL group_replication_local_address = '127.0.0.1:33061'");
				sql.execute("SET GLOBAL group_replication_group_seeds = '127.0.0.1:33061'");
				sql.execute("SET GLOBAL group_replication_bootstrap_group = ON");
				sql.execute("START GROUP_REPLICATION");
				sql.execute("SET GLOBAL group_replication_bootstrap_group = OFF");

				// Once ONLINE in the group, identity uses mysql-group:<group_name>
				DatabaseIdentity online = support.identify(conn);
				assertEquals("mysql-group:" + groupName, online.systemIdentifier());
				assertEquals(groupName, online.databaseId());
				assertEquals("mysql", online.databaseName());

				// Plan and apply with approvedPlanFile succeed using the group identity
				LocalDate month = thisMonth();
				String table = createTable(conn, "date", "created", month, month.plusMonths(1), false);
				File policyFile = policy(table, "MONTH", 1, "");
				File planFile = directory.resolve("gr-plan.json").toFile();

				PlanPartitionMaintenanceCommand planCmd = new PlanPartitionMaintenanceCommand();
				planCmd.setDataSource(root);
				planCmd.setPolicyFile(policyFile);
				planCmd.setOutputFile(planFile);
				planCmd.setRunDirectory(directory.resolve("gr-runs").toFile());
				planCmd.run();
				String planJson = Files.readString(planFile.toPath(), StandardCharsets.UTF_8);
				assertTrue(planJson.contains("\"mysql-group:" + groupName + "\""), planJson);

				ApplyPartitionMaintenanceCommand applyCmd = new ApplyPartitionMaintenanceCommand();
				applyCmd.setDataSource(root);
				applyCmd.setPolicyFile(policyFile);
				applyCmd.setApprovedPlanFile(planFile);
				applyCmd.setRunDirectory(directory.resolve("gr-runs").toFile());
				applyCmd.run();
				PartitionParentApplyResult applied = applyCmd.getResult().results().getFirst();
				assertEquals(Status.APPLIED, applied.status(), applied.message());
				assertEquals("mysql-group:" + groupName,
						applyCmd.getResult().run().identity().systemIdentifier());
			}
		}
	}
}
