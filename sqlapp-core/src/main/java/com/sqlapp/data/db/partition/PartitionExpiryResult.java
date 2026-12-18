package com.sqlapp.data.db.partition;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Result of one kind of expiry operation of one partitioned table: the detach,
 * the finish of a pending detach, the archive or the drop.
 *
 * @param status          result
 * @param failureKind     kind of failure, or {@code null}
 * @param sqlState        SQLSTATE of a database error, or {@code null}
 * @param message         explanation, or {@code null}
 * @param executedSql     SQL that was run, in order
 * @param partitions      partitions the operations were for, in order
 * @param deferredByLimit expired partitions left for later runs by the limit of
 *                        the policy
 * @param outcomes        each table that was confirmed in a state, in order:
 *                        detached by a detach or a finish of a pending detach,
 *                        moved by an archive or dropped by a drop, with the time
 *                        of the apply clock when it was confirmed
 */
public record PartitionExpiryResult(Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
		String message, List<String> executedSql, List<String> partitions, int deferredByLimit,
		List<Outcome> outcomes) {

	/**
	 * A table whose state was confirmed.
	 *
	 * @param id          identifier of the table (PostgreSQL OID)
	 * @param schemaName  schema of the table before the operation
	 * @param name        table name
	 * @param status      {@link Status#APPLIED} or {@link Status#VERIFIED_APPLIED}
	 * @param confirmedAt time of the apply clock when it was confirmed
	 */
	public record Outcome(long id, String schemaName, String name, Status status, Instant confirmedAt) {
	}

	/**
	 * A result without outcomes.
	 */
	public PartitionExpiryResult(Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
			String message, List<String> executedSql, List<String> partitions, int deferredByLimit) {
		this(status, failureKind, sqlState, message, executedSql, partitions, deferredByLimit, null);
	}

	/**
	 * @param outcomes outcomes to add
	 * @return this result with the outcomes added
	 */
	public PartitionExpiryResult withOutcomes(List<Outcome> outcomes) {
		List<Outcome> all = new java.util.ArrayList<>(this.outcomes);
		all.addAll(outcomes);
		return new PartitionExpiryResult(status, failureKind, sqlState, message, executedSql, partitions,
				deferredByLimit, all);
	}

	/** Result of the expiry operations of a table. */
	public enum Status {
		/** The policy has no expiry operation; expired partitions are only reported. */
		NONE,
		/** The operations ran and were committed. */
		APPLIED,
		/** Nothing to do. */
		NO_CHANGE,
		/** The policy has an expiry operation the apply does not allow. */
		NOT_ALLOWED,
		/**
		 * Not applied: the creation, the clock, the plan, an approval or a permission
		 * did not allow it.
		 */
		NOT_APPLIED,
		/** Not applied: another run holds the run lock of the table. */
		DEFERRED_CONCURRENT,
		/** The DDL failed and was rolled back. */
		FAILED,
		/** The commit was sent but its result is not known. */
		COMMIT_UNCERTAIN,
		/** The commit result was not known; the tables were then found in the new state. */
		VERIFIED_APPLIED,
		/** The commit result was not known; the tables were then found unchanged. */
		VERIFIED_NOT_APPLIED,
		/** The commit result was not known, and the tables are in neither state. */
		NEEDS_REVIEW,
		/**
		 * A detach of the table is pending: a concurrent detach was interrupted, or one
		 * of another program is waiting. It needs {@code FINALIZE}; no new detach is
		 * started.
		 */
		PENDING_DETACH
	}

	/** Results counted as success. */
	public static final Set<Status> SUCCESS = EnumSet.of(Status.NONE, Status.APPLIED, Status.NO_CHANGE,
			Status.VERIFIED_APPLIED);

	/** No expiry operation. */
	public static final PartitionExpiryResult NONE = new PartitionExpiryResult(Status.NONE, null, null, null, List.of(),
			List.of(), 0);

	public PartitionExpiryResult {
		executedSql = executedSql == null ? List.of() : List.copyOf(executedSql);
		partitions = partitions == null ? List.of() : List.copyOf(partitions);
		outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
	}

	public static PartitionExpiryResult of(Status status, String message) {
		return new PartitionExpiryResult(status, null, null, message, List.of(), List.of(), 0);
	}

	public boolean isSuccessful() {
		return SUCCESS.contains(status);
	}
}
