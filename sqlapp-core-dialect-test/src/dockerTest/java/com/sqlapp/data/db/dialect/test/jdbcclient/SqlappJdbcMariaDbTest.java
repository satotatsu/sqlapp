/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mariadb.MariaDBContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.jdbc.client.WriteException;
import com.sqlapp.jdbc.client.WriteOptions;

class SqlappJdbcMariaDbTest extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers.configure(new MariaDBContainer("mariadb:11.8")
				.withUrlParam("useCursorFetch", "true")));
	}

	/** ON DUPLICATE KEY UPDATE cannot be limited to one of several keys. */
	@Override
	@Test
	void mergeOnAUniqueKeyWithNullValues() {
		final WriteException e = assertThrows(WriteException.class,
				() -> client.merge(new Emp(null, "U1", "a"), WriteOptions.defaults().matchKey("code")));
		assertEquals(WriteException.Reason.UNSUPPORTED, e.getReason());
	}
}
