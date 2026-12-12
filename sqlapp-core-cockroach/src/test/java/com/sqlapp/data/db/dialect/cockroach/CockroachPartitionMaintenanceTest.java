package com.sqlapp.data.db.dialect.cockroach;

import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class CockroachPartitionMaintenanceTest {

	@Test
	void doesNotInheritPostgresPartitionMaintenance() {
		assertNull(new CockroachDB().createPartitionDdlFactory());
		assertNull(new CockroachDB().createPartitionInspector());
		assertNull(new CockroachDB().createPartitionApplySupport());
	}
}
