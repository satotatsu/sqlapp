/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;

/**
 * Foreign tables as partitions (file_fdw), the two acceptance cases that failed
 * on 2026-12-07: an expired foreign partition is reported and not detached, and
 * a foreign partition of a current period is not created again (42P17).
 */
class PostgresForeignPartitionTest {

	@TempDir
	Path directory;

	private static String query(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static String month(int month) {
		int year = month > 12 ? 2027 : 2026;
		int m = month > 12 ? month - 12 : month;
		return String.format("%d-%02d-01", year, m);
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres:11.22-bullseye", "postgres:18.4" })
	void foreignPartitionsAreReportedAndNotCreatedAgain(String image) throws Exception {
		try (PostgreSQLContainer db = new PostgreSQLContainer(image).withDatabaseName("sqlapp_foreign")
				.withUsername("sqlapp_test").withPassword(UUID.randomUUID().toString())) {
			db.start();
			PGSimpleDataSource dataSource = new PGSimpleDataSource();
			dataSource.setUrl(db.getJdbcUrl());
			dataSource.setUser(db.getUsername());
			dataSource.setPassword(db.getPassword());
			try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
				sql.execute("CREATE EXTENSION file_fdw");
				sql.execute("CREATE SERVER files FOREIGN DATA WRAPPER file_fdw");
				sql.execute("CREATE TABLE public.events (id int NOT NULL, created date NOT NULL) PARTITION BY RANGE (created)");
				// August 2026 (expired) and December 2026 (current) are foreign; the rest ordinary
				for (int month = 8; month <= 13; month++) {
					String name = "events_p" + month(month).substring(0, 7).replace("-", "");
					String bound = " FOR VALUES FROM ('" + month(month) + "') TO ('" + month(month + 1) + "')";
					if (month == 8 || month == 12) {
						sql.execute("CREATE FOREIGN TABLE public." + name + " PARTITION OF public.events" + bound
								+ " SERVER files OPTIONS (filename '/dev/null', format 'csv')");
					} else {
						sql.execute("CREATE TABLE public." + name + " PARTITION OF public.events" + bound);
					}
				}
				Path policy = directory.resolve("policies.yaml");
				Files.writeString(policy, """
						policies:
						  - id: events
						    table: public.events
						    interval: MONTH
						    timeZone: Asia/Tokyo
						    retention:
						      months: 2
						    expiry:
						      action: DETACH
						      mode: NORMAL
						""", StandardCharsets.UTF_8);

				PlanPartitionMaintenanceCommand plan = new PlanPartitionMaintenanceCommand();
				plan.setDataSource(dataSource);
				plan.setPolicyFile(policy.toFile());
				File output = directory.resolve("plan.json").toFile();
				plan.setOutputFile(output);
				plan.setFailOnProblems(false);
				plan.run();
				String json = Files.readString(output.toPath(), StandardCharsets.UTF_8);
				assertTrue(json.contains("EXPIRED_NOT_AUTOMATIC"), json);
				assertTrue(json.contains("events_p202608 is a FOREIGN"), json);
				assertFalse(json.contains("CREATE TABLE public.events_p202612"), json);

				ApplyPartitionMaintenanceCommand apply = new ApplyPartitionMaintenanceCommand();
				apply.setDataSource(dataSource);
				apply.setPolicyFile(policy.toFile());
				apply.setRunDirectory(directory.resolve("runs").toFile());
				apply.setAllowedExpiryOperations(Set.of(PartitionExpiry.Action.DETACH));
				apply.setLockTimeout(Duration.ofMillis(500));
				apply.run();
				PartitionParentApplyResult result = apply.getResult().results().getFirst();
				assertEquals(PartitionExpiryResult.Status.APPLIED, result.expiry().status(), result.expiry().message());
				// the oldest ordinary partition is detached; the foreign ones stay attached
				assertEquals("false", query(connection,
						"SELECT relispartition::text FROM pg_class WHERE relname = 'events_p202609'"));
				assertEquals("true", query(connection,
						"SELECT relispartition::text FROM pg_class WHERE relname = 'events_p202608'"));
				assertEquals("true", query(connection,
						"SELECT relispartition::text FROM pg_class WHERE relname = 'events_p202612'"));
				assertFalse(result.executedSql().stream().anyMatch(s -> s.contains("events_p202612")),
						result.executedSql().toString());
			}
		}
	}
}
