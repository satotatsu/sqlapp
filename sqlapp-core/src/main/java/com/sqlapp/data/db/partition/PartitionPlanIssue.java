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
		/**
		 * The partition key is not one date or date-time column, nor one expression
		 * that partition maintenance recognizes.
		 */
		UNSUPPORTED_KEY,
		/**
		 * The unit of an expression key ({@code month} or {@code day}) is not the
		 * interval of the policy.
		 */
		KEY_UNIT_MISMATCH,
		/** The time zone of an expression key is not the time zone of the policy. */
		KEY_TIME_ZONE_MISMATCH,
		/**
		 * A bound of an existing partition is not at the start of a unit of an
		 * expression key, so the partition cannot be matched to the periods of the
		 * policy. The table is stopped.
		 */
		BOUND_NOT_ALIGNED,
		/**
		 * On a database with upper bounds only, the highest partition ends more
		 * periods before the current one than the policy keeps; a new partition
		 * would take all of them, and they are not filled one by one. The table is
		 * stopped.
		 */
		PERIODS_MISSING,
		/**
		 * Bounds computed by the database repeat or go backwards. The table is
		 * stopped.
		 */
		KEY_BOUNDS_INVALID,
		/**
		 * An HOUR policy on a key of type {@code timestamp with time zone} uses a
		 * time zone with a future offset change, such as daylight saving time, which
		 * would fall on an hour boundary. The table is stopped; use UTC or a zone
		 * without such changes.
		 */
		TIME_ZONE_NOT_FIXED,
		/**
		 * The periods to keep, {@code ahead + 1} plus the retention, are more than
		 * the dialect suggests (a warning) or than {@code maxPartitions} of the
		 * policy (an error that stops the table).
		 */
		MANY_PARTITIONS,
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
		 * The default partition has rows of the range of a new partition, and the
		 * policy does not move them. The partition is not planned.
		 */
		DEFAULT_PARTITION_HAS_ROWS,
		/**
		 * The default partition has more rows of the range of a new partition than
		 * the policy moves ({@code maxRows}). The partition is not planned.
		 */
		DEFAULT_ROWS_OVER_LIMIT,
		/**
		 * Rows cannot be moved out of the default partition safely: a foreign key
		 * references the table, the table has row triggers or rules, or the default
		 * partition is not an ordinary table. The partition is not planned.
		 */
		DEFAULT_ROWS_NOT_MOVABLE,
		/**
		 * The table is published for logical replication, which sees the move of
		 * rows as a delete and an insert.
		 */
		DEFAULT_PARTITION_PUBLISHED,
		/**
		 * An expired partition is not detached automatically: its lower bound is
		 * MINVALUE, so it holds every older value. Handle it by hand.
		 */
		EXPIRED_NOT_AUTOMATIC,
		/** The dialect does not support partition maintenance or the operation. */
		UNSUPPORTED_OPERATION,
		/**
		 * The partition function is shared by more than one scheme or table, so
		 * SPLIT or MERGE would change other tables too.
		 */
		PARTITION_FUNCTION_SHARED,
		/**
		 * The table cannot switch partitions (for example, it has a non-aligned
		 * index, an indexed view, or a non-aligned columnstore index). Expiry is
		 * not planned; creation still runs.
		 */
		NOT_SWITCHABLE,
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
		DETACH_PENDING,
		/**
		 * The run records cannot be read, so no detached table is archived or
		 * dropped for the table.
		 */
		RETIRE_RECORDS_UNREADABLE,
		/**
		 * A detached table is not archived or dropped automatically: it changed
		 * since sqlapp detached it (name, schema, kind or inheritance), or an archive
		 * or drop of it ended unfinished or unknown. Check it by hand.
		 */
		RETIRE_NEEDS_REVIEW,
		/** The archive schema does not exist. Nothing is archived. */
		ARCHIVE_SCHEMA_MISSING,
		/**
		 * A name that {@code SET SCHEMA} would move, of the table, an index, an owned
		 * sequence or the row type, is used in the archive schema. The table is not
		 * archived.
		 */
		ARCHIVE_NAME_IN_USE,
		/**
		 * The record of a detached table has no detach time, so it is not dropped.
		 */
		DROP_TIME_UNKNOWN
	}

	public PartitionPlanIssue {
		Objects.requireNonNull(severity, "severity");
		Objects.requireNonNull(code, "code");
	}

	public boolean isError() {
		return severity == Severity.ERROR;
	}
}
