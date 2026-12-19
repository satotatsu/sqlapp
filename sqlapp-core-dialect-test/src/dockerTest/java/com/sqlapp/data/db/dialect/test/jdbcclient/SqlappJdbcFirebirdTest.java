/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.jdbc.client.WriteOptions;

class SqlappJdbcFirebirdTest extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		final GenericContainer<?> server = ReusableTestcontainers.configure(
				new GenericContainer<>(DockerImageName.parse("jacobalberty/firebird:v5.0"))
						.withEnv("ISC_PASSWORD", "masterkey")
						.withEnv("FIREBIRD_DATABASE", "test.fdb")
						.withExposedPorts(3050)
						.waitingFor(Wait.forHealthcheck()));
		ReusableTestcontainers.start(server);
		start(server, "jdbc:firebirdsql://localhost:" + server.getMappedPort(3050)
				+ "//firebird/data/test.fdb?encoding=UTF8&enableProtocol=12", "SYSDBA", "masterkey");
	}

	/** Firebird TIMESTAMP has 100-microsecond (0.0001s) precision. */
	@Override
	@Test
	void crudRoundTrip() {
		final Emp emp = new Emp(null, "C1", "日本語");
		emp.hiredAt = emp.hiredAt.withNano(123400000);
		client.insert(emp);
		assertNotNull(emp.id);
		final Emp read = find("C1");
		assertEquals(emp.id, read.id);
		assertEquals("日本語", read.name);
		assertEquals(0, emp.salary.compareTo(read.salary));
		assertEquals(emp.hiredAt, read.hiredAt);
		read.name = "changed";
		client.update(read, WriteOptions.defaults().expectOne());
		assertEquals("changed", find("C1").name);
		client.delete(read, WriteOptions.defaults().expectOne());
		assertNull(find("C1"));
	}
}
