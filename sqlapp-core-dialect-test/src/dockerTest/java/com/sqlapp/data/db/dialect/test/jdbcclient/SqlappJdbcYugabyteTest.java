/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;

import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

class SqlappJdbcYugabyteTest extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		final String image = System.getProperty("sqlapp.test.yugabyte.image", "yugabytedb/yugabyte:2026.1.2.0-b137");
		final GenericContainer<?> server = ReusableTestcontainers.configure(
				new GenericContainer<>(DockerImageName.parse(image))
						.withExposedPorts(5433)
						.withCommand("bin/yugabyted", "start", "--background=false"));
		ReusableTestcontainers.start(server);
		final String url = "jdbc:postgresql://localhost:" + server.getMappedPort(5433)
				+ "/yugabyte?connectTimeout=5";
		waitUntilReady(url, "yugabyte", "yugabyte");
		start(server, url, "yugabyte", "yugabyte");
	}

	private static void waitUntilReady(final String url, final String user, final String password) throws Exception {
		final long deadline = System.nanoTime() + Duration.ofMinutes(4).toNanos();
		while (true) {
			try (Connection c = DriverManager.getConnection(url, user, password)) {
				return;
			} catch (final SQLException e) {
				if (System.nanoTime() > deadline) {
					throw e;
				}
				Thread.sleep(1000);
			}
		}
	}
}
