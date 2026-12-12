/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.cockroach.model;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class CockroachMigrationModelExecutorTest {
	@Test
	void providerKeepsProductAndEngineBoundaries() {
		var provider = new CockroachMigrationModelExecutorProvider();
		assertTrue(provider.supports(new com.sqlapp.data.db.dialect.cockroach.CockroachDB()));
		assertFalse(provider.supports(com.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL150));
		assertFalse(provider.supports(com.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL110));
		assertInstanceOf(CockroachMigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(new com.sqlapp.data.db.dialect.cockroach.CockroachDB()));
	}
}
