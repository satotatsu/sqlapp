/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.yugabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;

/**
 * Partition maintenance on a YugabyteDB cluster of three nodes, where
 * {@code pg_control_system()} gives each node its own system identifier. The
 * connections of one run go to different nodes in turn, as behind a load
 * balancer, and a plan made through one node is applied through another.
 */
class YugabytePartitionMultiNodeTest {

	private static final String IMAGE = System.getProperty("sqlapp.test.yugabyte.image",
			"yugabytedb/yugabyte:2026.1.2.0-b137");

	private static final String FLAGS = "ysql_yb_ddl_transaction_block_enabled=true,"
			+ "enable_object_locking_for_table_locks=true,"
			+ "allowed_preview_flags_csv={ysql_yb_ddl_transaction_block_enabled,enable_object_locking_for_table_locks}";

	private static final Set<PartitionExpiry.Action> ALL = Set.of(PartitionExpiry.Action.DETACH,
			PartitionExpiry.Action.ARCHIVE, PartitionExpiry.Action.DROP);

	private static Network network;

	private static final List<GenericContainer<?>> NODES = new ArrayList<>();

	private static final List<PGSimpleDataSource> SOURCES = new ArrayList<>();

	@TempDir
	Path directory;

	private static GenericContainer<?> node(int number) {
		String name = "yb" + number;
		List<String> command = new ArrayList<>(List.of("bin/yugabyted", "start", "--background=false",
				"--advertise_address=" + name, "--tserver_flags=" + FLAGS, "--master_flags=" + FLAGS));
		if (number > 1) {
			command.add("--join=yb1");
		}
		return new GenericContainer<>(DockerImageName.parse(IMAGE)).withNetwork(network).withNetworkAliases(name)
				.withCreateContainerCmdModifier(c -> c.withHostName(name)).withExposedPorts(5433)
				.withCommand(command.toArray(String[]::new))
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));
	}

	private static PGSimpleDataSource dataSource(GenericContainer<?> container) {
		PGSimpleDataSource dataSource = new PGSimpleDataSource();
		dataSource.setUrl("jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5433)
				+ "/yugabyte?connectTimeout=5&socketTimeout=60");
		dataSource.setUser("yugabyte");
		dataSource.setPassword("yugabyte");
		return dataSource;
	}

	@BeforeAll
	static void startCluster() throws Exception {
		network = Network.newNetwork();
		for (int number = 1; number <= 3; number++) {
			GenericContainer<?> node = node(number);
			node.start();
			NODES.add(node);
			SOURCES.add(dataSource(node));
		}
		// every node answers and sees the three tablet servers
		SQLException last = null;
		for (int attempt = 0; attempt < 120; attempt++) {
			try {
				boolean ready = true;
				for (PGSimpleDataSource source : SOURCES) {
					try (Connection connection = source.getConnection()) {
						ready &= "3".equals(query(connection, "SELECT count(*) FROM yb_servers()"));
					}
				}
				if (ready) {
					return;
				}
			} catch (SQLException e) {
				last = e;
			}
			Thread.sleep(1000);
		}
		throw new IllegalStateException("The cluster did not become ready", last);
	}

	@AfterAll
	static void stopCluster() {
		for (int i = NODES.size() - 1; i >= 0; i--) {
			NODES.get(i).stop();
		}
		if (network != null) {
			network.close();
		}
	}

	/** Gives each new connection to the next node. */
	@SuppressWarnings("serial")
	private static final class RoundRobin extends PGSimpleDataSource {

		private final AtomicInteger next = new AtomicInteger();

		private final Set<String> systemIdentifiers = new java.util.concurrent.ConcurrentSkipListSet<>();

		@Override
		public Connection getConnection() throws SQLException {
			return getConnection(null, null);
		}

		@Override
		public Connection getConnection(String user, String password) throws SQLException {
			Connection connection = SOURCES.get(Math.floorMod(next.getAndIncrement(), SOURCES.size())).getConnection();
			systemIdentifiers.add(query(connection, "SELECT system_identifier::text FROM pg_control_system()"));
			return connection;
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

	private ApplyPartitionMaintenanceCommand apply(javax.sql.DataSource dataSource, File policy) {
		ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policy);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.setAllowedExpiryOperations(ALL);
		command.setLockTimeout(Duration.ofSeconds(2));
		return command;
	}

	private PartitionParentApplyResult run(javax.sql.DataSource dataSource, File policy) {
		ApplyPartitionMaintenanceCommand command = apply(dataSource, policy);
		command.run();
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

	@Test
	void runsWhoseConnectionsReachDifferentNodes() throws Exception {
		RoundRobin dataSource = new RoundRobin();
		try (Connection connection = SOURCES.getFirst().getConnection();
				Statement sql = connection.createStatement()) {
			createTable(sql, "spread");
			File policy = policy("spread");
			PartitionParentApplyResult first = run(dataSource, policy);
			assertEquals(PartitionExpiryResult.Status.APPLIED, first.expiry().status(), first.expiry().message());
			assertEquals("false", partitionOf(connection, "spread_p202608"));
			// the detach record of one node is found through the others
			PartitionParentApplyResult second = run(dataSource, policy);
			assertEquals(PartitionExpiryResult.Status.APPLIED, second.archive().status(), second.archive().message());
			assertEquals("archive", schemaOf(connection, "spread_p202608"));
			age();
			PartitionParentApplyResult third = run(dataSource, policy);
			assertEquals(PartitionExpiryResult.Status.APPLIED, third.drop().status(), third.drop().message());
			assertEquals(null, schemaOf(connection, "spread_p202608"));
		}
		// the runs did reach nodes with different system identifiers
		assertTrue(dataSource.systemIdentifiers.size() > 1, dataSource.systemIdentifiers.toString());
	}

	@Test
	void appliesThroughAnotherNodeAPlanMadeThroughOne() throws Exception {
		try (Connection connection = SOURCES.getFirst().getConnection();
				Statement sql = connection.createStatement()) {
			createTable(sql, "planned");
			File policy = policy("planned");
			File output = directory.resolve("plan.json").toFile();
			PlanPartitionMaintenanceCommand plan = new PlanPartitionMaintenanceCommand();
			plan.setDataSource(SOURCES.getFirst());
			plan.setPolicyFile(policy);
			plan.setRunDirectory(directory.resolve("runs").toFile());
			plan.setOutputFile(output);
			plan.run();
			try (Connection other = SOURCES.get(1).getConnection()) {
				assertNotEquals(query(connection, "SELECT system_identifier::text FROM pg_control_system()"),
						query(other, "SELECT system_identifier::text FROM pg_control_system()"));
			}
			ApplyPartitionMaintenanceCommand command = apply(SOURCES.get(1), policy);
			command.setApprovedPlanFile(output);
			command.run();
			PartitionParentApplyResult result = command.getResult().results().getFirst();
			assertEquals(PartitionExpiryResult.Status.APPLIED, result.expiry().status(), result.expiry().message());
			assertEquals("false", partitionOf(connection, "planned_p202608"));
		}
	}
}
