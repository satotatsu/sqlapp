/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** Acquires, renews, and owner-fences one migration job lease. */
public final class BulkMigrationJobLeaseManager {
	private final BulkMigrationJobLeaseStore store;
	private final String ownerId;
	private final Duration duration;
	private final Clock clock;

	public BulkMigrationJobLeaseManager(final BulkMigrationJobLeaseStore store, final String ownerId,
			final Duration duration) {
		this(store, ownerId, duration, Clock.systemUTC());
	}

	BulkMigrationJobLeaseManager(final BulkMigrationJobLeaseStore store, final String ownerId, final Duration duration,
			final Clock clock) {
		this.store = Objects.requireNonNull(store, "store");
		if (ownerId == null || ownerId.isBlank()) {
			throw new IllegalArgumentException("ownerId must not be empty");
		}
		if (ownerId.length() > BulkMigrationJobLease.ID_MAX_LENGTH) {
			throw new IllegalArgumentException("ownerId is too long");
		}
		this.ownerId = ownerId;
		this.duration = Objects.requireNonNull(duration, "duration");
		if (duration.isZero() || duration.isNegative()) {
			throw new IllegalArgumentException("duration must be positive");
		}
		if (duration.compareTo(Duration.ofNanos(2)) < 0) {
			throw new IllegalArgumentException("duration must be at least 2 nanoseconds");
		}
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	/** Acquires the logical job while recording the exact executing plan. */
	public LeaseHandle acquire(final BulkMigrationJobPlan plan) throws SQLException {
		Objects.requireNonNull(plan, "plan").validateUnchanged();
		final LeaseHandle handle = acquire(plan.getJobId(), plan.getFingerprint());
		try {
			handle.getLease().validateAgainst(plan);
			return handle;
		} catch (RuntimeException | Error failure) {
			try {
				handle.close();
			} catch (SQLException releaseFailure) {
				failure.addSuppressed(releaseFailure);
			}
			throw failure;
		}
	}

	/** Acquires explicit identifiers for low-level coordination. */
	public LeaseHandle acquire(final String jobId, final String planFingerprint) throws SQLException {
		final Instant now = Instant.now(clock);
		final BulkMigrationJobLease lease = new BulkMigrationJobLease(jobId, planFingerprint, ownerId,
				java.util.UUID.randomUUID().toString(), now.plus(duration));
		if (!store.tryAcquire(lease, now)) {
			throw new BulkMigrationJobLeaseUnavailableException(jobId);
		}
		return new LeaseHandle(lease);
	}

	public final class LeaseHandle implements AutoCloseable {
		private volatile BulkMigrationJobLease lease;
		private volatile boolean closed;

		private LeaseHandle(final BulkMigrationJobLease lease) {
			this.lease = lease;
		}

		public synchronized BulkMigrationJobLease getLease() {
			return lease;
		}

		public synchronized void renew() throws SQLException {
			if (closed) {
				throw new IllegalStateException("Migration job lease is already closed");
			}
			final Instant now = Instant.now(clock);
			final BulkMigrationJobLease renewed = new BulkMigrationJobLease(lease.jobId(), lease.planFingerprint(),
					lease.ownerId(), lease.acquisitionId(), now.plus(duration));
			if (!store.renew(renewed, now)) {
				throw new BulkMigrationJobLeaseUnavailableException(lease.jobId());
			}
			lease = renewed;
		}

		/**
		 * Fences a commit of {@code transaction} without writing the lease, when the
		 * store's database admits a single writer and the transaction already holds its
		 * write lock. Deliberately not synchronized: a background renewal may be
		 * blocked on that very lock while holding this handle.
		 *
		 * @return false when the store cannot fence this way (renew instead)
		 * @throws BulkMigrationJobLeaseUnavailableException when another acquisition
		 *                                                   owns the job
		 */
		public boolean fenceWithin(final java.sql.Connection transaction) throws SQLException {
			if (closed) {
				throw new IllegalStateException("Migration job lease is already closed");
			}
			if (!store.fencesWithinWriteTransaction(transaction)) {
				return false;
			}
			final BulkMigrationJobLease current = lease;
			if (!store.ownedWithin(transaction, current)) {
				throw new BulkMigrationJobLeaseUnavailableException(current.jobId());
			}
			return true;
		}

		/** Whether a renewal failure only waited on a single-writer database lock. */
		public boolean isWriterLockConflict(final SQLException failure) {
			return store.isWriterLockConflict(failure);
		}

		public synchronized LeaseHandle validateAgainst(final BulkMigrationJobPlan plan) {
			if (closed) {
				throw new IllegalStateException("Migration job lease is already closed");
			}
			lease.validateAgainst(plan);
			return this;
		}

		public BulkMigrationJobLeaseHeartbeat startHeartbeat() {
			Duration interval = duration.dividedBy(3);
			if (interval.isZero()) {
				interval = Duration.ofNanos(1);
			}
			return startHeartbeat(interval);
		}

		public BulkMigrationJobLeaseHeartbeat startHeartbeat(final Duration interval) {
			Objects.requireNonNull(interval, "interval");
			if (interval.isZero() || interval.isNegative() || interval.compareTo(duration) >= 0) {
				throw new IllegalArgumentException(
						"heartbeat interval must be positive and shorter than lease duration");
			}
			return new BulkMigrationJobLeaseHeartbeat(this, interval);
		}

		@Override
		public synchronized void close() throws SQLException {
			if (!closed) {
				store.release(lease);
				closed = true;
			}
		}
	}
}
