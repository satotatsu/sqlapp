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
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult.Status;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.exceptions.CommandException;

/**
 * Archive and drop of partitions detached by earlier runs, through the plan
 * and apply commands, on PostgreSQL. Each run is a new command with the same
 * records directory, as consecutive scheduled runs are. The drop delay is
 * passed by moving the confirmation time in the records back, as time passing
 * would.
 */
class PostgresPartitionRetirementTest {

	private static final Set<PartitionExpiry.Action> ALL = Set.of(PartitionExpiry.Action.DETACH,
			PartitionExpiry.Action.ARCHIVE, PartitionExpiry.Action.DROP);

	@TempDir
	Path directory;

	private static PostgreSQLContainer main;

	@BeforeAll
	static void startMain() {
		main = container("postgres:18.4");
		main.start();
	}

	@AfterAll
	static void stopMain() {
		if (main != null) {
			main.stop();
		}
	}

	private static PostgreSQLContainer container(String image) {
		return new PostgreSQLContainer(image).withDatabaseName("sqlapp_retire").withUsername("sqlapp_test")
				.withPassword(UUID.randomUUID().toString()).withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))));
	}

	private static PGSimpleDataSource dataSource(PostgreSQLContainer db, String user, String password) {
		PGSimpleDataSource dataSource = new PGSimpleDataSource();
		dataSource.setUrl(db.getJdbcUrl());
		dataSource.setUser(user);
		dataSource.setPassword(password);
		return dataSource;
	}

	private static PGSimpleDataSource dataSource(PostgreSQLContainer db) {
		return dataSource(db, db.getUsername(), db.getPassword());
	}

	/** A table partitioned by month with August 2026 to January 2027, in {@code schema}. */
	private static void createTable(Statement sql, String schema, String table) throws SQLException {
		sql.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
		sql.execute("CREATE SCHEMA IF NOT EXISTS archive");
		sql.execute("CREATE TABLE " + schema + "." + table
				+ " (id int NOT NULL, created date NOT NULL, note text) PARTITION BY RANGE (created)");
		for (int month = 8; month <= 13; month++) {
			int year = month > 12 ? 2027 : 2026;
			int m = month > 12 ? month - 12 : month;
			String from = String.format("%d-%02d-01", year, m);
			String to = m == 12 ? (year + 1) + "-01-01" : String.format("%d-%02d-01", year, m + 1);
			String name = table + String.format("_p%d%02d", year, m);
			sql.execute("CREATE TABLE " + schema + "." + name + " PARTITION OF " + schema + "." + table
					+ " FOR VALUES FROM ('" + from + "') TO ('" + to + "')");
			sql.execute("ALTER TABLE " + schema + "." + name + " ADD CONSTRAINT " + name + "_pkey PRIMARY KEY (id)");
			sql.execute("INSERT INTO " + schema + "." + table + " VALUES (" + month + ", '" + from + "', 'n')");
		}
	}

	private File policy(String table, String expiryExtra) throws Exception {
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
				%s""".formatted(table, table, expiryExtra.indent(6)), StandardCharsets.UTF_8);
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

	private PartitionParentApplyResult runFailing(PGSimpleDataSource dataSource, File policy, String approved) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy);
		if (approved != null) {
			command.setApprovedPlanFile(new File(approved));
		}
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

	@ParameterizedTest
	@ValueSource(strings = { "postgres:11.22-bullseye", "postgres:14.22", "postgres:18.4" })
	void detachesThenArchivesThenDropsInLaterRuns(String image) throws Exception {
		try (PostgreSQLContainer db = container(image)) {
			db.start();
			PGSimpleDataSource dataSource = dataSource(db);
			try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
				createTable(sql, "public", "events");
				File policy = policy("events", """
						archive:
						  schema: archive
						drop:
						  after:
						    months: 3
						""");
				PartitionParentApplyResult first = run(dataSource, policy);
				assertEquals(Status.APPLIED, first.expiry().status(), first.expiry().message());
				assertEquals(1, first.expiry().outcomes().size());
				// detached in this run: not archived in it
				assertEquals(Status.NO_CHANGE, first.archive().status(), first.archive().message());
				assertEquals("public", schemaOf(connection, "events_p202608"));

				PartitionParentApplyResult second = run(dataSource, policy);
				assertEquals(Status.APPLIED, second.archive().status(), second.archive().message());
				assertEquals("archive", schemaOf(connection, "events_p202608"));
				// the index of the primary key moves with the table
				assertEquals("archive", schemaOf(connection, "events_p202608_pkey"));
				assertEquals("1", query(connection, "SELECT count(*) FROM archive.events_p202608"));
				// archived in this run, not due: not dropped
				assertEquals(Status.NO_CHANGE, second.drop().status(), second.drop().message());

				age();
				PartitionParentApplyResult third = run(dataSource, policy);
				assertEquals(Status.APPLIED, third.archive().status(), third.archive().message());
				assertEquals("archive", schemaOf(connection, "events_p202609"));
				assertEquals(Status.APPLIED, third.drop().status(), third.drop().message());
				assertEquals(List.of("DROP TABLE archive.events_p202608 RESTRICT"), third.drop().executedSql());
				assertEquals(null, schemaOf(connection, "events_p202608"));
				assertEquals("0", query(connection,
						"SELECT count(*) FROM pg_locks WHERE locktype = 'advisory'"));

				PartitionParentApplyResult fourth = run(dataSource, policy);
				assertEquals(Status.APPLIED, fourth.drop().status(), fourth.drop().message());
				assertEquals(null, schemaOf(connection, "events_p202609"));
				PartitionParentApplyResult fifth = run(dataSource, policy);
				assertEquals(Status.NO_CHANGE, fifth.archive().status());
				assertEquals(Status.NO_CHANGE, fifth.drop().status());
			}
		}
	}

	@Test
	void dropsWithoutArchiveAndStopsAtADependentView() throws Exception {
		PGSimpleDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
			createTable(sql, "public", "viewed");
			File policy = policy("viewed", """
					drop:
					  after:
					    days: 30
					""");
			run(dataSource, policy);
			sql.execute("CREATE VIEW public.viewed_old AS SELECT * FROM public.viewed_p202608");
			age();
			PartitionParentApplyResult failed = runFailing(dataSource, policy, null);
			assertEquals(Status.FAILED, failed.drop().status());
			assertEquals("2BP01", failed.drop().sqlState());
			assertEquals("public", schemaOf(connection, "viewed_p202608"));
			sql.execute("DROP VIEW public.viewed_old");
			PartitionParentApplyResult dropped = run(dataSource, policy);
			assertEquals(Status.APPLIED, dropped.drop().status(), dropped.drop().message());
			assertEquals(null, schemaOf(connection, "viewed_p202608"));
		}
	}

	@Test
	void aNameInUseInTheArchiveSchemaStopsThePlanAndTheApply() throws Exception {
		PGSimpleDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
			createTable(sql, "public", "clash");
			File policy = policy("clash", """
					archive:
					  schema: archive
					drop:
					  after:
					    days: 1
					""");
			run(dataSource, policy);
			sql.execute("CREATE TABLE archive.clash_p202608_pkey (x int)");
			PlanPartitionMaintenanceCommand plan = new PlanPartitionMaintenanceCommand();
			plan.setDataSource(dataSource);
			plan.setPolicyFile(policy);
			plan.setRunDirectory(directory.resolve("runs").toFile());
			File output = directory.resolve("clash-plan.json").toFile();
			plan.setOutputFile(output);
			CommandException e = assertThrows(CommandException.class, plan::run);
			assertTrue(e.getMessage().contains("archive or drop"), e.getMessage());
			String json = Files.readString(output.toPath(), StandardCharsets.UTF_8);
			assertTrue(json.contains("ARCHIVE_NAME_IN_USE"), json);
			assertTrue(json.contains("relation clash_p202608_pkey"), json);
			PartitionParentApplyResult result = runFailing(dataSource, policy, null);
			assertEquals(Status.NOT_APPLIED, result.archive().status());
			assertEquals(Status.NOT_APPLIED, result.drop().status());
			assertEquals("public", schemaOf(connection, "clash_p202608"));
		}
	}

	@Test
	void anApprovedPlanListsTheArchiveAndRejectsAChangedTable() throws Exception {
		PGSimpleDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
			createTable(sql, "public", "approved");
			File policy = policy("approved", """
					archive:
					  schema: archive
					""");
			run(dataSource, policy);
			File output = directory.resolve("approved-plan.json").toFile();
			PlanPartitionMaintenanceCommand plan = new PlanPartitionMaintenanceCommand();
			plan.setDataSource(dataSource);
			plan.setPolicyFile(policy);
			plan.setRunDirectory(directory.resolve("runs").toFile());
			plan.setOutputFile(output);
			plan.run();
			String json = Files.readString(output.toPath(), StandardCharsets.UTF_8);
			String oid = query(connection, "SELECT oid FROM pg_class WHERE relname = 'approved_p202608'");
			assertTrue(json.contains("\"operation\" : \"ARCHIVE_TABLE\""), json);
			assertTrue(json.contains("\"tableId\" : " + oid), json);
			// renamed after the plan: not archived, and the approved plan no longer matches
			sql.execute("ALTER TABLE public.approved_p202608 RENAME TO approved_kept");
			PartitionParentApplyResult rejected = runFailing(dataSource, policy, output.getPath());
			assertEquals(Status.NOT_APPLIED, rejected.archive().status());
			assertTrue(rejected.archive().message().contains("approved plan"), rejected.archive().message());
			assertEquals("public", schemaOf(connection, "approved_kept"));
			sql.execute("ALTER TABLE public.approved_kept RENAME TO approved_p202608");
			// the rejected run detached the next partition, so plan again
			plan = new PlanPartitionMaintenanceCommand();
			plan.setDataSource(dataSource);
			plan.setPolicyFile(policy);
			plan.setRunDirectory(directory.resolve("runs").toFile());
			plan.setOutputFile(output);
			plan.run();
			ApplyPartitionMaintenanceCommand command = apply(dataSource, policy);
			command.setApprovedPlanFile(output);
			command.run();
			assertEquals(Status.APPLIED, command.getResult().results().getFirst().archive().status());
			assertEquals("archive", schemaOf(connection, "approved_p202608"));
		}
	}

	@Test
	void aLockOnTheTableTimesOutAndNothingIsLeft() throws Exception {
		PGSimpleDataSource dataSource = dataSource(main);
		try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement();
				Connection other = dataSource.getConnection(); Statement holder = other.createStatement()) {
			createTable(sql, "public", "locked");
			File policy = policy("locked", """
					archive:
					  schema: archive
					""");
			run(dataSource, policy);
			other.setAutoCommit(false);
			holder.execute("LOCK TABLE public.locked_p202608 IN ACCESS SHARE MODE");
			PartitionParentApplyResult result = runFailing(dataSource, policy, null);
			assertEquals(Status.FAILED, result.archive().status());
			assertEquals(FailureKind.LOCK_TIMEOUT, result.archive().failureKind());
			assertEquals("55P03", result.archive().sqlState());
			other.rollback();
			assertEquals("public", schemaOf(connection, "locked_p202608"));
			assertEquals("0", query(connection, "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory'"));
			assertEquals(Status.APPLIED, run(dataSource, policy).archive().status());
		}
	}

	@Test
	void theOwnerOfTheParentAloneCannotArchive() throws Exception {
		PGSimpleDataSource admin = dataSource(main);
		String password = UUID.randomUUID().toString();
		try (Connection connection = admin.getConnection(); Statement sql = connection.createStatement()) {
			sql.execute("CREATE ROLE retire_parent LOGIN PASSWORD '" + password + "'");
			sql.execute("CREATE ROLE retire_child");
			sql.execute("CREATE SCHEMA owned AUTHORIZATION retire_parent");
			sql.execute("CREATE SCHEMA IF NOT EXISTS archive");
			sql.execute("GRANT USAGE, CREATE ON SCHEMA archive TO retire_parent");
			sql.execute("GRANT USAGE ON SCHEMA owned TO retire_child");
			// the database identity, which the run records are matched with
			sql.execute("GRANT EXECUTE ON FUNCTION pg_control_system() TO retire_parent");
			PGSimpleDataSource parentOwner = dataSource(main, "retire_parent", password);
			try (Connection owner = parentOwner.getConnection(); Statement ownerSql = owner.createStatement()) {
				ownerSql.execute("CREATE TABLE owned.shared (id int NOT NULL, created date NOT NULL) PARTITION BY RANGE (created)");
				ownerSql.execute("CREATE TABLE owned.shared_p202608 PARTITION OF owned.shared FOR VALUES FROM ('2026-08-01') TO ('2026-09-01')");
				ownerSql.execute("CREATE TABLE owned.shared_p202612 PARTITION OF owned.shared FOR VALUES FROM ('2026-12-01') TO ('2027-01-01')");
				ownerSql.execute("CREATE TABLE owned.shared_p202701 PARTITION OF owned.shared FOR VALUES FROM ('2027-01-01') TO ('2027-02-01')");
			}
			sql.execute("ALTER TABLE owned.shared_p202608 OWNER TO retire_child");
			Path file = directory.resolve("owned.yaml");
			Files.writeString(file, """
					policies:
					  - id: shared
					    table: owned.shared
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    retention:
					      months: 2
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      archive:
					        schema: archive
					""", StandardCharsets.UTF_8);
			PartitionParentApplyResult first = run(parentOwner, file.toFile());
			assertEquals(Status.APPLIED, first.expiry().status(), first.expiry().message());
			PartitionParentApplyResult second = runFailing(parentOwner, file.toFile(), null);
			assertEquals(Status.NOT_APPLIED, second.archive().status());
			assertTrue(second.archive().message().contains("owner"), second.archive().message());
			assertFalse(second.archive().executedSql().iterator().hasNext());
			assertEquals("owned", schemaOf(connection, "shared_p202608"));
		}
	}
}
