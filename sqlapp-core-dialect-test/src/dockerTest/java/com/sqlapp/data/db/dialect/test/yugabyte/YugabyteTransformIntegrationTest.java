/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.yugabyte;

import java.sql.*;
import java.time.Duration;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import com.sqlapp.data.db.dialect.test.DistributedPostgresTransformIntegrationSupport;

class YugabyteTransformIntegrationTest extends DistributedPostgresTransformIntegrationSupport {
	private final GenericContainer<?> database = new GenericContainer<>(
			DockerImageName.parse("yugabytedb/yugabyte:2026.1.2.0-b137"))
			.withExposedPorts(5433)
			.withCommand("bin/yugabyted", "start", "--background=false",
					"--tserver_flags=ysql_yb_ddl_transaction_block_enabled=true")
			.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));

	@BeforeAll
	void start() throws Exception {
		database.start();
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try (var c = open(); var sql = c.createStatement()) {
				sql.execute("SELECT 1");
				return;
			} catch (SQLException failure) {
				last = failure;
				Thread.sleep(1000);
			}
		}
		throw last;
	}

	@AfterAll
	void stop() {
		database.stop();
	}

	@Override
	protected Connection open() throws SQLException {
		return DriverManager
				.getConnection(
						"jdbc:postgresql://" + database.getHost() + ":" + database.getMappedPort(5433)
								+ "/yugabyte?sslmode=disable&connectTimeout=5&socketTimeout=60",
						"yugabyte", "yugabyte");
	}
}
