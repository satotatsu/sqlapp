/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.yugabyte;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.dialect.test.postgres.PostgresPartitionAttachDetachTest;

/**
 * Real-engine verification of schema-diff {@code ATTACH PARTITION} and
 * {@code DETACH PARTITION} on YugabyteDB 2025.2.
 */
class YugabytePartitionAttachDetachTest {

	private static final String IMAGE = System.getProperty("sqlapp.test.yugabyte.partitionDiff.image",
			"yugabytedb/yugabyte:2025.2.0.0-b131");

	@Test
	void verifiesAttachDetachAndRealDbDiffsOnYugabyte2025_2() throws Exception {
		try (GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(IMAGE))
				.withExposedPorts(5433)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)))
				.withCommand("bin/yugabyted", "start", "--background=false")) {
			container.start();
			PGSimpleDataSource dataSource = new PGSimpleDataSource();
			dataSource.setUrl("jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5433)
					+ "/yugabyte?connectTimeout=5&socketTimeout=60");
			dataSource.setUser("yugabyte");
			dataSource.setPassword("yugabyte");
			waitReady(dataSource);
			try (Connection connection = dataSource.getConnection()) {
				PostgresPartitionAttachDetachTest.verifyAll(connection);
			}
		}
	}

	private static void waitReady(PGSimpleDataSource dataSource) throws Exception {
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
				statement.execute("SELECT 1");
				return;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(1000);
			}
		}
		throw new IllegalStateException("YSQL did not become ready", last);
	}
}
