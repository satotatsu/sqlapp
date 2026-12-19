/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.oracle.OracleContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

class SqlappJdbcOracleTest extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers.configure(new OracleContainer("gvenzl/oracle-free:23-slim-faststart")));
	}
}
