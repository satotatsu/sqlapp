/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;

/**
 * Atomic persistence contract keyed by a stable migration job ID. The stored
 * plan fingerprint identifies the exact configuration currently holding it.
 */
public interface BulkMigrationJobLeaseStore {
	Optional<BulkMigrationJobLease> load(String jobId) throws SQLException;

	/** Acquires an absent or expired lease atomically. */
	boolean tryAcquire(BulkMigrationJobLease lease, Instant now) throws SQLException;

	/** Renews only the same owner's unexpired lease atomically. */
	boolean renew(BulkMigrationJobLease lease, Instant now) throws SQLException;

	/** Releases only when both job and owner still match. */
	void release(String jobId, String ownerId) throws SQLException;

	/**
	 * Whether {@link #ownedWithin} can fence a commit on {@code transaction}. Only
	 * stores whose database admits a single writer at a time answer true: once the
	 * transaction has written, no other connection can take the lease over until it
	 * ends, so reading the lease row is a sufficient fence.
	 */
	default boolean fencesWithinWriteTransaction(final java.sql.Connection transaction) throws SQLException {
		return false;
	}

	/**
	 * Reads the lease through {@code transaction} and checks this exact
	 * acquisition.
	 */
	default boolean ownedWithin(final java.sql.Connection transaction, final BulkMigrationJobLease lease)
			throws SQLException {
		throw new java.sql.SQLFeatureNotSupportedException("Lease store does not support write-transaction fencing");
	}

	/**
	 * Whether a failed renewal only waited on another connection's write lock of a
	 * single-writer database (typically this job's own open chunk transaction).
	 */
	default boolean isWriterLockConflict(final SQLException failure) {
		return false;
	}

	/**
	 * Releases only this exact acquisition. Built-in stores override atomically.
	 */
	default void release(final BulkMigrationJobLease lease) throws SQLException {
		throw new java.sql.SQLFeatureNotSupportedException(
				"Lease store must implement atomic acquisition-token release");
	}
}
