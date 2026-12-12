/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;

/** Synchronous lifecycle callbacks for resumable migration chunks. */
public interface ChunkedBulkMigrationListener {
	ChunkedBulkMigrationListener NO_OP = new ChunkedBulkMigrationListener() {
	};

	default void onChunkStarted(final ChunkedBulkMigrationProgress progress) {
	}

	/**
	 * Checks ownership after checkpoint DML and immediately before a managed
	 * commit. In external-store mode this runs before saving the checkpoint; data
	 * writes may already be durable. Also invoked for the final completion
	 * checkpoint and on every retry.
	 */
	default void beforeCheckpointCommit(final String migrationId) throws SQLException {
	}

	/**
	 * Same fence for a commit managed on {@code transaction}, which has already
	 * written the checkpoint (and the chunk) and therefore holds the target's write
	 * locks. Defaults to {@link #beforeCheckpointCommit(String)}.
	 */
	default void beforeCheckpointCommit(final String migrationId, final Connection transaction) throws SQLException {
		beforeCheckpointCommit(migrationId);
	}

	default void onChunkCompleted(final ChunkedBulkMigrationProgress progress) {
	}

	default void onChunkFailed(final ChunkedBulkMigrationProgress progress, final Throwable cause) {
	}

	default void onChunkRetry(final ChunkedBulkMigrationProgress progress, final SQLException cause,
			final int retryNumber, final long backoffMillis) {
	}

	/** Reports a retry of the final complete-checkpoint transaction. */
	default void onCompletionCheckpointRetry(final String migrationId, final SQLException cause, final int retryNumber,
			final long backoffMillis) {
	}

	/** Requests a safe pause after this completed chunk. */
	default boolean pauseAfterChunk(final ChunkedBulkMigrationProgress progress) {
		return false;
	}
}
