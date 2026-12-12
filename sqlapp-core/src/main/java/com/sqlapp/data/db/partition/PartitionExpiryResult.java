package com.sqlapp.data.db.partition;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Result of the expiry operations of one table.
 *
 * @param status          result
 * @param failureKind     kind of failure, or {@code null}
 * @param sqlState        SQLSTATE of a database error, or {@code null}
 * @param message         explanation, or {@code null}
 * @param executedSql     SQL that was run, in order
 * @param partitions      partitions the operations were for, in order
 * @param deferredByLimit expired partitions left for later runs by the limit of
 *                        the policy
 */
public record PartitionExpiryResult(Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
		String message, List<String> executedSql, List<String> partitions, int deferredByLimit) {

	/** Result of the expiry operations of a table. */
	public enum Status {
		/** The policy has no expiry operation; expired partitions are only reported. */
		NONE,
		/** The partitions were detached and committed. */
		APPLIED,
		/** No expired partition to detach. */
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
		/** The commit result was not known; the partitions were then found detached. */
		VERIFIED_APPLIED,
		/** The commit result was not known; the partitions were then found attached. */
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
	}

	public static PartitionExpiryResult of(Status status, String message) {
		return new PartitionExpiryResult(status, null, null, message, List.of(), List.of(), 0);
	}

	public boolean isSuccessful() {
		return SUCCESS.contains(status);
	}
}
