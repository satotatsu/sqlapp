/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Owns every connection target; never accepts an external JDBC URL or host
 * volume.
 */
abstract class ClickHouseDockerTestSupport {
	private static GenericContainer<?> source;
	private static GenericContainer<?> peer;

	@BeforeAll
	static void startClickHouse() throws Exception {
		source = start(System.getProperty("sqlapp.test.clickhouse.image", "clickhouse/clickhouse-server:25.8.33.6"));
	}

	protected static String sourceUrl() {
		return url(source);
	}

	protected static String peerUrl() throws Exception {
		if (peer == null)
			peer = start(
					System.getProperty("sqlapp.test.clickhouse.peerImage", "clickhouse/clickhouse-server:24.8.14.39"));
		return url(peer);
	}

	private static String url(GenericContainer<?> database) {
		return "jdbc:clickhouse:http://" + database.getHost() + ":" + database.getMappedPort(8123) + "/default";
	}

	private static GenericContainer<?> start(String image) throws Exception {
		var database = new GenericContainer<>(DockerImageName.parse(image)).withEnv("CLICKHOUSE_SKIP_USER_SETUP", "1")
				.withExposedPorts(8123)
				.waitingFor(Wait.forHttp("/ping").forPort(8123).withStartupTimeout(Duration.ofMinutes(2)));
		try {
			database.start();
			try (var connection = DriverManager.getConnection(url(database), "default", "");
					var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT version()")) {
				assertTrue(rows.next());
				assertEquals(image.substring(image.lastIndexOf(':') + 1), rows.getString(1));
				System.out.println("ClickHouse Docker server: " + rows.getString(1));
			}
			return database;
		} catch (Exception | Error failure) {
			try {
				database.stop();
			} catch (RuntimeException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
	}

	@AfterAll
	static void stopClickHouse() throws Exception {
		try {
			assertNoTestDatabases(source);
			assertNoTestDatabases(peer);
		} finally {
			try {
				if (peer != null)
					peer.stop();
			} finally {
				try {
					if (source != null)
						source.stop();
				} finally {
					source = null;
					peer = null;
				}
			}
		}
	}

	private static void assertNoTestDatabases(GenericContainer<?> database) throws Exception {
		if (database == null)
			return;
		try (var connection = DriverManager.getConnection(url(database), "default", "");
				var statement = connection.createStatement();
				var rows = statement
						.executeQuery("SELECT count() FROM system.databases WHERE startsWith(name,'sqlapp_test_')")) {
			assertTrue(rows.next());
			assertEquals(0, rows.getLong(1), "Test databases must be dropped before stopping their container");
		}
	}
}
