/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

class SqlappJdbcPostgresTest extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers.configure(new PostgreSQLContainer("postgres:17.9")));
	}
}
