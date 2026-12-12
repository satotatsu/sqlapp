package com.sqlapp.data.db.partition;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * A problem found while planning.
 *
 * @param severity      severity
 * @param code          kind of problem
 * @param partitionName partition the problem is about, or {@code null}
 * @param periodStart   start of the period the problem is about, in local wall
 *                      time of the policy, or {@code null}
 * @param message       message
 */
public record PartitionPlanIssue(Severity severity, Code code, String partitionName, LocalDateTime periodStart,
		String message) {

	/** Severity. */
	public enum Severity {
		/** The plan can be used, but needs attention. */
		WARNING,
		/** The affected operations are not planned. */
		ERROR
	}

	/** Kind of problem. */
	public enum Code {
		/** The table of the policy is not found. */
		TABLE_NOT_FOUND,
		/** The table name without a schema matches tables in more than one schema. */
		AMBIGUOUS_TABLE,
		/** Another policy has the same id. */
		DUPLICATE_POLICY_ID,
		/** Another policy is for the same table. */
		DUPLICATE_POLICY_TABLE,
		/** The table is not partitioned by RANGE. */
		NOT_RANGE_PARTITIONED,
		/** The partition key is not one date or date-time column. */
		UNSUPPORTED_KEY,
		/** A bound of an existing partition cannot be read. The table is stopped. */
		UNREADABLE_BOUND,
		/** A period overlaps part of an existing partition. The table is stopped. */
		OVERLAPPING_PARTITION,
		/**
		 * A period boundary does not exist, or exists twice, in local time of the
		 * policy time zone (daylight saving time). The affected periods are not
		 * planned.
		 */
		LOCAL_TIME_NOT_UNIQUE,
		/**
		 * An existing partition holds more than one period: the layout differs from the
		 * policy.
		 */
		COVERED_BY_LARGER_PARTITION,
		/** A period is inside a partition with no upper bound (MAXVALUE). */
		COVERED_BY_UNBOUNDED_PARTITION,
		/** The name of a new partition is used by another table. */
		NAME_IN_USE,
		/** The name of a new partition is longer than the database allows. */
		NAME_TOO_LONG,
		/**
		 * The identifier length limit of the database is not known, so names are not
		 * checked.
		 */
		IDENTIFIER_LIMIT_UNKNOWN,
		/**
		 * A default partition exists. A new partition can be added only when the
		 * default partition has no rows of its range, and adding it scans the default
		 * partition.
		 */
		DEFAULT_PARTITION_PRESENT,
		/**
		 * An expired partition is not detached automatically: its lower bound is
		 * MINVALUE, so it holds every older value. Handle it by hand.
		 */
		EXPIRED_NOT_AUTOMATIC,
		/** The dialect does not support partition maintenance or the operation. */
		UNSUPPORTED_OPERATION,
		/**
		 * The policy detaches with CONCURRENTLY, which the database does not allow
		 * while the table has a default partition. It does not fall back to a normal
		 * detach.
		 */
		CONCURRENT_DETACH_WITH_DEFAULT,
		/**
		 * A concurrent detach of a partition is pending. No new partition is detached
		 * until it is finished with {@code FINALIZE}, by hand or with
		 * {@link PartitionExpiry#finalizePending()}.
		 */
		DETACH_PENDING
	}

	public PartitionPlanIssue {
		Objects.requireNonNull(severity, "severity");
		Objects.requireNonNull(code, "code");
	}

	public boolean isError() {
		return severity == Severity.ERROR;
	}
}
