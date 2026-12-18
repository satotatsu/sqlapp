/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */


package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.NativeUpsertStrategy;
import com.sqlapp.jdbc.client.WriteEntities.OrderLine;

/**
 * Native UPSERT strategy per dialect version, and the SQL each strategy sends.
 * SQL of other products is captured on an H2 connection where it fails to run;
 * no external database is contacted.
 */
class DialectUpsertTest {

	private static Dialect dialect(final String product, final int major, final int minor) {
		return DialectResolver.getInstance().getDialect(product, major, minor);
	}

	private TestDatabase database;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	@Test
	void strategiesFollowVersionBoundaries() {
		assertEquals(null, dialect("H2", 1, 4).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect("H2", 2, 3).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT,
				dialect("HSQL Database Engine", 2, 7).getNativeUpsertStrategy());
		assertEquals(null, dialect("PostgreSQL", 9, 4).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.INSERT_ON_CONFLICT, dialect("PostgreSQL", 9, 5).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.INSERT_ON_CONFLICT, dialect("PostgreSQL", 14, 0).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect("PostgreSQL", 16, 0).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.INSERT_ON_DUPLICATE_KEY, dialect("MySQL", 8, 0).getNativeUpsertStrategy());
		assertEquals(null, dialect("Oracle", 9, 0).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect("Oracle", 19, 0).getNativeUpsertStrategy());
		assertEquals(null, dialect("Microsoft SQL Server", 9, 0).getNativeUpsertStrategy());
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT,
				dialect("Microsoft SQL Server", 16, 0).getNativeUpsertStrategy());
		assertTrue(dialect("Microsoft SQL Server", 16, 0).requiresSessionSettingForExplicitIdentityValues());
		assertFalse(dialect("H2", 2, 3).requiresSessionSettingForExplicitIdentityValues());
	}

	private String upsertSql(final Dialect dialect) {
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).dialect(dialect)
				.schema(WriteFixture.orderLine()).register(OrderLine.class).build();
		database.preparedSql.clear();
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.merge(new OrderLine(1, 1, "a", 1)));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason(), e.getMessage());
		assertEquals(1, database.preparedSql.size());
		return database.preparedSql.get(0);
	}

	@Test
	void nativeSqlPerStrategy() {
		final String postgres95 = upsertSql(dialect("PostgreSQL", 9, 5));
		assertTrue(postgres95.contains("ON CONFLICT ON CONSTRAINT pk_order_line"), postgres95);
		final String postgres16 = upsertSql(dialect("PostgreSQL", 16, 0));
		assertTrue(postgres16.startsWith("MERGE INTO order_line"), postgres16);
		final String mysql = upsertSql(dialect("MySQL", 8, 0));
		assertTrue(mysql.contains("ON DUPLICATE KEY"), mysql);
		final String oracle = upsertSql(dialect("Oracle", 19, 0));
		assertTrue(oracle.startsWith("MERGE INTO") && oracle.contains("DUAL"), oracle);
		final String sqlServer = upsertSql(dialect("Microsoft SQL Server", 16, 0));
		assertTrue(sqlServer.contains("HOLDLOCK"), sqlServer);
		for (final String sql : List.of(postgres95, postgres16, mysql, oracle, sqlServer)) {
			assertFalse(sql.contains("SELECT COUNT"), sql);
		}
	}
}
