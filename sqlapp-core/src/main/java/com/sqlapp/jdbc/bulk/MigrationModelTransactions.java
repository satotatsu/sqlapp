/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Per-model DML publication for engines whose DDL prevents whole-run rollback.
 */
public final class MigrationModelTransactions {
	public enum Outcome {
		COMMIT_UNCERTAIN, ROLLBACK_UNCONFIRMED, PUBLISHED_CONNECTION_RESTORE_FAILED
	}

	@FunctionalInterface
	public interface Work {
		void execute() throws SQLException;
	}

	@FunctionalInterface
	public interface FailureFactory {
		SQLException create(Outcome outcome, Throwable cause);
	}

	private MigrationModelTransactions() {
	}

	/**
	 * Owns one complete connection transaction. Work must contain DML only, never
	 * DDL or commits. A failed rollback must not be followed by auto-commit
	 * restoration or cleanup that could commit pending changes. Lost commit
	 * acknowledgement remains uncertain even if rollback is acknowledged later.
	 */
	public static void publish(Connection connection, Work work, FailureFactory failures) throws SQLException {
		java.util.Objects.requireNonNull(connection, "connection");
		java.util.Objects.requireNonNull(work, "work");
		java.util.Objects.requireNonNull(failures, "failures");
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("Model publication requires an auto-commit connection");
		boolean commitAttempted = false, ended = false, committed = false;
		Throwable problem = null;
		connection.setAutoCommit(false);
		try {
			work.execute();
			commitAttempted = true;
			connection.commit();
			ended = true;
			committed = true;
		} catch (SQLException | RuntimeException failure) {
			problem = failure;
			try {
				connection.rollback();
				ended = true;
			} catch (SQLException | RuntimeException rollback) {
				failure.addSuppressed(rollback);
				var outcome = failures.create(commitAttempted ? Outcome.COMMIT_UNCERTAIN : Outcome.ROLLBACK_UNCONFIRMED,
						failure);
				problem = outcome;
				throw outcome;
			}
			if (commitAttempted) {
				var outcome = failures.create(Outcome.COMMIT_UNCERTAIN, failure);
				problem = outcome;
				throw outcome;
			}
			throw failure;
		} finally {
			if (ended)
				try {
					connection.setAutoCommit(true);
				} catch (SQLException restore) {
					if (problem != null)
						problem.addSuppressed(restore);
					else if (committed)
						throw failures.create(Outcome.PUBLISHED_CONNECTION_RESTORE_FAILED, restore);
					else
						throw restore;
				}
		}
	}
}
