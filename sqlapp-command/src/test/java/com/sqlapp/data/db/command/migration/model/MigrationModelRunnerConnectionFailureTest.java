/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;

/**
 * Connection failures around the end of a transactional run, on DuckDB with a
 * connection that fails on purpose.
 */
class MigrationModelRunnerConnectionFailureTest {
	private static final String SECRET = "row value 4242-secret";

	private static final MigrationModelPlan PLAN = MigrationModelPlan
			.of(List.of(new MigrationModel("output", "SELECT 1 AS id", Materialization.TABLE)), List.of());

	/**
	 * A connection whose named method fails with a message that quotes a row value.
	 */
	private static Connection failing(final Connection connection, final String method, final boolean onEnable) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, invoked, arguments) -> {
					if (invoked.getName().equals(method)
							&& (!method.equals("setAutoCommit") || Boolean.valueOf(onEnable).equals(arguments[0]))) {
						throw new SQLException("Duplicate key: " + SECRET, "23505", 7,
								new SQLException("Detail: " + SECRET));
					}
					try {
						return invoked.invoke(connection, arguments);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
	}

	private static void assertNoSecret(final Throwable failure) {
		for (Throwable current = failure; current != null; current = current.getCause()) {
			assertFalse(String.valueOf(current.getMessage()).contains(SECRET), current.toString());
			for (final Throwable suppressed : current.getSuppressed()) {
				assertNoSecret(suppressed);
			}
		}
	}

	@Test
	void failedAutoCommitRestoreAfterCommitKeepsTheResult() throws Exception {
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:")) {
			final var failure = assertThrows(MigrationModelTransactionException.class,
					() -> MigrationModelRunner.run(failing(duckdb, "setAutoCommit", true), PLAN));
			assertEquals(MigrationModelTransactionException.Outcome.CONNECTION_RESTORE_FAILED, failure.outcome());
			assertNotNull(failure.result());
			assertTrue(failure.result().committed());
			assertEquals(failure.result().runId(), failure.runId());
			assertNoSecret(failure);
			duckdb.setAutoCommit(true);
			try (var statement = duckdb.createStatement(); var rows = statement.executeQuery("SELECT id FROM output")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
			}
		}
	}

	@Test
	void lostCommitDoesNotKeepTheDriverMessage() throws Exception {
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:")) {
			final var failure = assertThrows(MigrationModelTransactionException.class,
					() -> MigrationModelRunner.run(failing(duckdb, "commit", false), PLAN));
			assertEquals(MigrationModelTransactionException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
			final var cause = assertInstanceOf(SQLException.class, failure.getCause());
			assertEquals("23505", cause.getSQLState());
			assertEquals(7, cause.getErrorCode());
			assertNoSecret(failure);
		}
	}

	@Test
	void unconfirmedRollbackDoesNotKeepTheDriverMessage() throws Exception {
		final var plan = MigrationModelPlan.of(
				List.of(new MigrationModel("output", "SELECT * FROM missing_input", Materialization.TABLE)), List.of());
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:")) {
			final var failure = assertThrows(MigrationModelTransactionException.class,
					() -> MigrationModelRunner.run(failing(duckdb, "rollback", false), plan));
			assertEquals(MigrationModelTransactionException.Outcome.ROLLBACK_UNCONFIRMED, failure.outcome());
			assertNoSecret(failure);
		}
	}
}
