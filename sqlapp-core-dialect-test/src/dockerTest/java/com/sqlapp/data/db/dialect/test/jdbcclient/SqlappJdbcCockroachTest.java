/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

class SqlappJdbcCockroachTest extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		final GenericContainer<?> server = ReusableTestcontainers.configure(
				new GenericContainer<>(DockerImageName.parse("cockroachdb/cockroach:v25.4.0"))
						.withExposedPorts(26257)
						.withCreateContainerCmdModifier(command -> command.withEntrypoint("/cockroach/cockroach"))
						.withCommand("start-single-node", "--insecure", "--listen-addr=0.0.0.0:26257",
								"--store=type=mem,size=0.25", "--cache=64MiB", "--max-sql-memory=256MiB"));
		ReusableTestcontainers.start(server);
		start(server, "jdbc:postgresql://localhost:" + server.getMappedPort(26257)
				+ "/defaultdb?sslmode=disable&connectTimeout=5", "root", "");
	}
}
