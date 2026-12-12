/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class MigrationModelTransactionsTest {
	@Test
	void refusesBorrowedTransactionsWithoutExecutingOrCommittingCallerWork() throws Exception {
		AtomicBoolean work = new AtomicBoolean();
		Connection connection = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("getAutoCommit"))
						return false;
					throw new AssertionError("Must not mutate caller transaction: " + method.getName());
				});
		assertThrows(IllegalArgumentException.class, () -> MigrationModelTransactions.publish(connection,
				() -> work.set(true), (outcome, cause) -> new SQLException(outcome.name(), cause)));
		assertFalse(work.get());
	}
}
