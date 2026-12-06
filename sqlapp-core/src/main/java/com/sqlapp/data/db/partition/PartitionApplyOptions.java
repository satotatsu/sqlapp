package com.sqlapp.data.db.partition;

import java.time.Duration;
import java.time.Instant;

/**
 * Options of {@link PartitionApplier}.
 *
 * @param baseTime              time to plan for, or {@code null} for the time
 *                              the apply starts
 * @param lockTimeout           longest wait for one lock: from 1 millisecond to
 *                              one day
 * @param statementTimeout      longest time of one statement: from 1
 *                              millisecond to one day
 * @param verificationLockWait  longest wait for the run lock when a commit
 *                              result is checked: from 1 millisecond to one day
 * @param approvedPlan          plan approved earlier, or {@code null} to apply
 *                              the plan made at the time of the apply
 */
public record PartitionApplyOptions(Instant baseTime, Duration lockTimeout, Duration statementTimeout,
		Duration verificationLockWait, PartitionApprovedPlan approvedPlan) {

	public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofSeconds(3);

	public static final Duration DEFAULT_STATEMENT_TIMEOUT = Duration.ofSeconds(30);

	public static final Duration DEFAULT_VERIFICATION_LOCK_WAIT = Duration.ofSeconds(30);

	public PartitionApplyOptions {
		lockTimeout = positive(lockTimeout, DEFAULT_LOCK_TIMEOUT, "lockTimeout");
		statementTimeout = positive(statementTimeout, DEFAULT_STATEMENT_TIMEOUT, "statementTimeout");
		verificationLockWait = positive(verificationLockWait, DEFAULT_VERIFICATION_LOCK_WAIT,
				"verificationLockWait");
	}

	public static PartitionApplyOptions defaults() {
		return new PartitionApplyOptions(null, null, null, null, null);
	}

	/** Shortest time limit: databases take time limits in milliseconds. */
	public static final Duration MIN_TIMEOUT = Duration.ofMillis(1);

	/**
	 * Longest time limit of this version. It is a limit of its own, not the check
	 * that a time is finite.
	 */
	public static final Duration MAX_TIMEOUT = Duration.ofDays(1);

	private static Duration positive(Duration value, Duration defaultValue, String name) {
		if (value == null) {
			return defaultValue;
		}
		if (value.compareTo(MIN_TIMEOUT) < 0) {
			throw new IllegalArgumentException(name + " must be 1 millisecond or more: " + value
					+ " (a shorter time would be read as no limit)");
		}
		if (value.compareTo(MAX_TIMEOUT) > 0) {
			throw new IllegalArgumentException(
					name + " must be one day or less, which is a limit of this version: " + value);
		}
		return value;
	}
}
