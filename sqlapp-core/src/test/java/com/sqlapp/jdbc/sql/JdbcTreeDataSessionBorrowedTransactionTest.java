/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.TransactionOutcome;

class JdbcTreeDataSessionBorrowedTransactionTest {

	@Test
	void writesAreFlushedButNeverCommittedOrRolledBack() throws Exception {
		try (var raw = database()) {
			List<String> calls = new ArrayList<>();
			var connection = recording(raw, calls);
			var table = table(raw);
			JdbcTreeDataExecutionResult result;
			try (var session = new JdbcTreeDataSession(connection, table)) {
				session.setRootBatchSize(2);
				result = session.executeInTransaction(active -> {
					for (int i = 1; i <= 5; i++) {
						var row = active.newRow(table);
						row.put("ID", i);
						row.put("V", i * 10);
						row.insert();
					}
				});
			}
			assertTrue(result.successful());
			assertEquals(TransactionOutcome.PENDING, result.remainingTransaction());
			assertEquals(0, result.commits());
			assertFalse(calls.contains("commit"), calls.toString());
			assertFalse(calls.stream().anyMatch(c -> c.startsWith("rollback")), calls.toString());
			assertFalse(calls.stream().anyMatch(c -> c.startsWith("setAutoCommit") || c.equals("close")),
					calls.toString());
			// Flushed into the open transaction; the caller decides.
			assertEquals(5, count(raw));
			raw.rollback();
			assertEquals(0, count(raw));
		}
	}

	@Test
	void failureLeavesTheRollbackToTheCaller() throws Exception {
		try (var raw = database()) {
			List<String> calls = new ArrayList<>();
			var connection = recording(raw, calls);
			var table = table(raw);
			try (var session = new JdbcTreeDataSession(connection, table)) {
				var failure = assertThrows(IllegalStateException.class, () -> session.executeInTransaction(active -> {
					var row = active.newRow(table);
					row.put("ID", 1);
					row.insert();
					throw new IllegalStateException("business failure");
				}));
				var evidence = JdbcTreeDataExecutionFailure.result(failure).orElseThrow();
				assertEquals(TransactionOutcome.PENDING, evidence.remainingTransaction());
			}
			assertFalse(calls.stream().anyMatch(c -> c.startsWith("rollback") || c.equals("commit")), calls.toString());
			raw.rollback();
		}
	}

	@Test
	void settingsThatCommitAreRejectedBeforeAnySql() throws Exception {
		try (var raw = database()) {
			var table = table(raw);
			try (var session = new JdbcTreeDataSession(raw, table)) {
				session.setCommitEveryRootBatches(1);
				assertThrows(IllegalStateException.class, () -> session.executeInTransaction(active -> {
					fail("work must not run");
				}));
			}
			try (var session = new JdbcTreeDataSession(raw, table)) {
				session.setRestart(JdbcTreeDataRestart.selfExcluding());
				assertThrows(IllegalStateException.class, () -> session.executeInTransaction(active -> {
					fail("work must not run");
				}));
			}
			// Set from the work: the setter fails before the setting can reach SQL.
			List<String> calls = new ArrayList<>();
			var recorded = recording(raw, calls);
			for (var restart : List.of(JdbcTreeDataRestart.selfExcluding(),
					JdbcTreeDataRestart.checkpoint("job", List.of("ID"), untouchedStore()))) {
				try (var session = new JdbcTreeDataSession(recorded, table)) {
					var failure = assertThrows(IllegalStateException.class,
							() -> session.executeInTransaction(active -> {
								active.setRestart(restart);
								fail("setRestart must fail");
							}));
					assertTrue(failure.getMessage().contains("restart"), failure.getMessage());
					assertEquals(JdbcTreeDataRestart.none(), session.getRestart());
				}
			}
			try (var session = new JdbcTreeDataSession(recorded, table)) {
				session.setRootBatchSize(1);
				var failure = assertThrows(IllegalStateException.class, () -> session.executeInTransaction(active -> {
					var row = active.newRow(table);
					row.put("ID", 1);
					row.insert();
					active.setCommitEveryRootBatches(1);
					fail("setCommitEveryRootBatches must fail");
				}));
				assertTrue(failure.getMessage().contains("periodically"), failure.getMessage());
				assertEquals(Long.MAX_VALUE, session.getCommitEveryRootBatches());
			}
			assertFalse(calls.stream().anyMatch(c -> c.equals("commit") || c.startsWith("rollback")), calls.toString());
			raw.rollback();
			raw.setAutoCommit(true);
			try (var session = new JdbcTreeDataSession(raw, table)) {
				assertThrows(IllegalStateException.class, () -> session.executeInTransaction(active -> {
				}));
			}
		}
	}

	/** A checkpoint store that fails if the session ever uses it. */
	private static com.sqlapp.jdbc.bulk.TransactionalBulkMigrationCheckpointStore untouchedStore() {
		return (com.sqlapp.jdbc.bulk.TransactionalBulkMigrationCheckpointStore) Proxy.newProxyInstance(
				JdbcTreeDataSessionBorrowedTransactionTest.class.getClassLoader(),
				new Class<?>[] { com.sqlapp.jdbc.bulk.TransactionalBulkMigrationCheckpointStore.class },
				(proxy, method, args) -> {
					throw new AssertionError("checkpoint store used: " + method.getName());
				});
	}

	private static Connection recording(Connection real, List<String> calls) {
		return (Connection) Proxy.newProxyInstance(JdbcTreeDataSessionBorrowedTransactionTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					calls.add(method.getName());
					try {
						return method.invoke(real, args);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
	}

	private static Table table(Connection connection) throws SQLException {
		var table = new Table("CHILD_TABLE").setSchemaName("PUBLIC");
		table.setDialect(DialectResolver.getInstance().getDialect(connection));
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("V").setDataType(DataType.INT));
		table.setPrimaryKey((String) null, table.getColumns().get("ID"));
		return table;
	}

	private static Connection database() throws SQLException {
		var connection = DriverManager.getConnection("jdbc:hsqldb:mem:" + UUID.randomUUID(), "sa", "");
		try (var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE CHILD_TABLE(ID INT PRIMARY KEY, V INT)");
		}
		connection.setAutoCommit(false);
		return connection;
	}

	private static long count(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM CHILD_TABLE")) {
			rows.next();
			return rows.getLong(1);
		}
	}
}
