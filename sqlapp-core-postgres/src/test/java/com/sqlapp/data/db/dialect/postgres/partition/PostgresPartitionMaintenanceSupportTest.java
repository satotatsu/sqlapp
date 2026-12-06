package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.Postgres150;

class PostgresPartitionMaintenanceSupportTest {

	@Test
	void isSupportedByPostgres10AndLater() {
		for (Dialect dialect : new Dialect[] { DialectHolder.postgreSQL100, DialectHolder.postgreSQL110,
				DialectHolder.postgreSQL140, DialectHolder.postgreSQL180, DialectHolder.postgreSQL190 }) {
			assertNotNull(dialect.createPartitionDdlFactory(), dialect.toString());
			assertNotNull(dialect.createPartitionInspector(), dialect.toString());
		}
		assertNull(DialectHolder.postgreSQL96.createPartitionDdlFactory());
		assertNull(DialectHolder.postgreSQL96.createPartitionInspector());
	}

	/** A product built on PostgreSQL is not enabled by inheritance. */
	@Test
	void isNotInheritedByProductsBuiltOnPostgres() {
		Dialect derived = new Postgres150(() -> null) {
			private static final long serialVersionUID = 1L;
		};
		assertNull(derived.createPartitionDdlFactory());
		assertNull(derived.createPartitionInspector());
	}
}
