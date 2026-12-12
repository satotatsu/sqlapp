/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.cockroach;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.time.Duration;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import com.sqlapp.data.db.dialect.test.DistributedPostgresTransformIntegrationSupport;

class CockroachTransformIntegrationTest extends DistributedPostgresTransformIntegrationSupport {
	private final GenericContainer<?> database = new GenericContainer<>(DockerImageName.parse(image()))
			.withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/cockroach/cockroach")).withExposedPorts(26257)
			.withCommand("start-single-node", "--insecure", "--listen-addr=0.0.0.0:26257", "--store=type=mem,size=0.25",
					"--cache=64MiB", "--max-sql-memory=256MiB")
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
		return DriverManager.getConnection("jdbc:postgresql://" + database.getHost() + ":"
				+ database.getMappedPort(26257) + "/defaultdb?sslmode=disable&connectTimeout=5&socketTimeout=60",
				"root", "");
	}

	protected String image() {
		return "cockroachdb/cockroach:v25.4.0";
	}

	@Test
	void restoresTransactionLocalDdlAndIntegerSettings() throws Exception {
		Object autocommit = scalar("SELECT current_setting('autocommit_before_ddl')");
		Object intSize = scalar("SELECT current_setting('default_int_size')");
		connection.commit();
		var model = model("fact", com.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE, true);
		var executor = begin(model);
		executor.materialize(connection, model, "SELECT 1 AS id,'one' AS value");
		assertEquals("off", scalar("SELECT current_setting('autocommit_before_ddl')"));
		assertEquals("4", scalar("SELECT current_setting('default_int_size')"));
		connection.commit();
		assertEquals(autocommit, scalar("SELECT current_setting('autocommit_before_ddl')"));
		assertEquals(intSize, scalar("SELECT current_setting('default_int_size')"));
	}

	@Test
	void rejectsDdlAutocommitEnabledAfterBegin() throws Exception {
		var model = model("fact", com.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE, true);
		var executor = begin(model);
		sql("SET LOCAL autocommit_before_ddl=on");
		org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, model, "SELECT 1 AS id,'one' AS value"));
		connection.rollback();
		org.junit.jupiter.api.Assertions.assertNull(scalar("SELECT to_regclass('" + schema + ".fact')"));
	}

	@Test
	void rejectsAnUnmanagedViewOwnershipStore() throws Exception {
		connection.commit();
		connection.setAutoCommit(true);
		sql("SET search_path TO " + schema);
		sql("CREATE TABLE _sqlapp_transform_views(id integer)");
		sql("INSERT INTO _sqlapp_transform_views VALUES(7)");
		connection.setAutoCommit(false);
		var view = model("summary", com.sqlapp.data.schemas.migration.MigrationModel.Materialization.VIEW, false);
		assertThrows(IllegalArgumentException.class, () -> begin(view));
		connection.rollback();
		assertEquals(7L, ((Number) scalar("SELECT id FROM _sqlapp_transform_views")).longValue());
		assertNull(scalar("SELECT to_regclass('" + schema + ".summary')"));
	}

}
