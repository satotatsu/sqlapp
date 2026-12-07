package com.sqlapp.data.db.partition;

import java.util.Objects;

/**
 * What a policy does with expired partitions. Without it, expired partitions are
 * only reported. An expiry operation also needs to be allowed by the apply
 * ({@link PartitionApplyOptions#allowedExpiryOperations()}).
 *
 * @param action    operation
 * @param mode      how to detach
 * @param maxPerRun most expired partitions of one table to start in one run,
 *                  1 or more; {@code null} means 1
 */
public record PartitionExpiry(Action action, Mode mode, Integer maxPerRun) {

	/** Operation on an expired partition. */
	public enum Action {
		/** Detach the partition; it stays as an ordinary table. */
		DETACH
	}

	/** How a partition is detached. */
	public enum Mode {
		/** {@code DETACH PARTITION} in a transaction. */
		NORMAL,
		/** {@code DETACH PARTITION ... CONCURRENTLY}; not supported yet. */
		CONCURRENTLY
	}

	/** Default of {@link #maxPerRun()}. */
	public static final int DEFAULT_MAX_PER_RUN = 1;

	public PartitionExpiry {
		Objects.requireNonNull(action, "action");
		Objects.requireNonNull(mode, "mode");
		if (mode == Mode.CONCURRENTLY) {
			throw new IllegalArgumentException("DETACH CONCURRENTLY is not supported in this version");
		}
		if (maxPerRun == null) {
			maxPerRun = DEFAULT_MAX_PER_RUN;
		}
		if (maxPerRun < 1) {
			throw new IllegalArgumentException("maxPerRun must be 1 or more: " + maxPerRun);
		}
	}
}
