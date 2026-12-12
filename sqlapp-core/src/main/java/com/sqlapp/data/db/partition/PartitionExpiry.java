package com.sqlapp.data.db.partition;

import java.util.Objects;

/**
 * What a policy does with expired partitions. Without it, expired partitions
 * are only reported. An expiry operation also needs to be allowed by the apply
 * ({@link PartitionApplyOptions#allowedExpiryOperations()}).
 *
 * @param action          operation
 * @param mode            how to detach
 * @param maxPerRun       most expired partitions of one table to start in one
 *                        run, 1 or more; {@code null} means 1. A finish of a
 *                        pending detach counts as one.
 * @param finalizePending {@code true} to finish, before anything else, a
 *                        concurrent detach of this table that sqlapp started
 *                        and that was interrupted: the apply must allow
 *                        {@link Action#FINALIZE} and a start record of the run
 *                        must match the database, the table and the partition
 */
public record PartitionExpiry(Action action, Mode mode, Integer maxPerRun, boolean finalizePending) {

	/** Operation on an expired partition. */
	public enum Action {
		/** Detach the partition; it stays as an ordinary table. */
		DETACH,
		/**
		 * Finish a pending concurrent detach with {@code DETACH PARTITION ...
		 * FINALIZE}. Only the apply allows it; a policy asks for it with
		 * {@link PartitionExpiry#finalizePending()}.
		 */
		FINALIZE
	}

	/** How a partition is detached. */
	public enum Mode {
		/** {@code DETACH PARTITION} in a transaction. */
		NORMAL,
		/**
		 * {@code DETACH PARTITION ... CONCURRENTLY}, outside a transaction (PostgreSQL
		 * 14 or later). It is not used while the table has a default partition, and it
		 * never falls back to {@link #NORMAL}. An interrupted detach stays pending and
		 * needs {@code FINALIZE}.
		 */
		CONCURRENTLY
	}

	/** Default of {@link #maxPerRun()}. */
	public static final int DEFAULT_MAX_PER_RUN = 1;

	/** @return the mode of the DDL */
	public PartitionDdlFactory.DetachMode detachMode() {
		return mode == Mode.CONCURRENTLY ? PartitionDdlFactory.DetachMode.CONCURRENTLY
				: PartitionDdlFactory.DetachMode.NORMAL;
	}

	/**
	 * An expiry that does not finish pending detaches.
	 */
	public PartitionExpiry(Action action, Mode mode, Integer maxPerRun) {
		this(action, mode, maxPerRun, false);
	}

	public PartitionExpiry {
		Objects.requireNonNull(action, "action");
		if (action != Action.DETACH) {
			throw new IllegalArgumentException("The action of a policy must be DETACH: " + action);
		}
		Objects.requireNonNull(mode, "mode");
		if (maxPerRun == null) {
			maxPerRun = DEFAULT_MAX_PER_RUN;
		}
		if (maxPerRun < 1) {
			throw new IllegalArgumentException("maxPerRun must be 1 or more: " + maxPerRun);
		}
	}
}
