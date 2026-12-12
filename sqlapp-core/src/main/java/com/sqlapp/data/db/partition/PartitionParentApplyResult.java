package com.sqlapp.data.db.partition;

import java.util.List;

/**
 * Result of applying the plan of one table.
 *
 * @param policyId     policy id
 * @param schemaName   schema of the table, or {@code null}
 * @param tableName    table name, or {@code null}
 * @param parent       table as found under the run lock, or {@code null}
 * @param status       result
 * @param failureKind  kind of failure, or {@code null}
 * @param sqlState     SQLSTATE of a database error, or {@code null}
 * @param message      explanation, or {@code null}
 * @param executedSql  SQL that was run, in order
 * @param plan         plan the result is based on: the plan made under the run
 *                     lock when there is one
 * @param recordFailed {@code true} when the result could not be recorded
 * @param expiry       result of the expiry operations, run after the creation
 *                     in their own transaction
 * @param recovery     result of finishing a pending detach, run before anything
 *                     else
 */
public record PartitionParentApplyResult(String policyId, String schemaName, String tableName,
		ParentTableIdentity parent, Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
		String message, List<String> executedSql, PartitionPolicyResult plan, boolean recordFailed,
		PartitionExpiryResult expiry, PartitionExpiryResult recovery) {

	/** Result of a table. */
	public enum Status {
		/** The partitions were created and committed. */
		APPLIED,
		/** Nothing to create. */
		NO_CHANGE,
		/**
		 * Not applied: the plan, a precondition, a permission or an approval did not
		 * allow it.
		 */
		NOT_APPLIED,
		/** Not applied: another run held the run lock. */
		DEFERRED_CONCURRENT,
		/** The DDL failed and was rolled back. */
		FAILED,
		/** The commit was sent but its result is not known. */
		COMMIT_UNCERTAIN,
		/**
		 * The commit result was not known, and the database was then found in the
		 * planned state. This does not prove that this run committed it.
		 */
		VERIFIED_APPLIED,
		/**
		 * The commit result was not known, and the database was then found unchanged.
		 */
		VERIFIED_NOT_APPLIED,
		/** The commit result was not known, and the database is in neither state. */
		NEEDS_REVIEW
	}

	public PartitionParentApplyResult {
		executedSql = executedSql == null ? List.of() : List.copyOf(executedSql);
		expiry = expiry == null ? PartitionExpiryResult.NONE : expiry;
		recovery = recovery == null ? PartitionExpiryResult.NONE : recovery;
	}

	/**
	 * A result without a recovery.
	 */
	public PartitionParentApplyResult(String policyId, String schemaName, String tableName, ParentTableIdentity parent,
			Status status, PartitionApplySupport.FailureKind failureKind, String sqlState, String message,
			List<String> executedSql, PartitionPolicyResult plan, boolean recordFailed, PartitionExpiryResult expiry) {
		this(policyId, schemaName, tableName, parent, status, failureKind, sqlState, message, executedSql, plan,
				recordFailed, expiry, null);
	}

	/**
	 * A result without expiry operations.
	 */
	public PartitionParentApplyResult(String policyId, String schemaName, String tableName, ParentTableIdentity parent,
			Status status, PartitionApplySupport.FailureKind failureKind, String sqlState, String message,
			List<String> executedSql, PartitionPolicyResult plan, boolean recordFailed) {
		this(policyId, schemaName, tableName, parent, status, failureKind, sqlState, message, executedSql, plan,
				recordFailed, null, null);
	}

	PartitionParentApplyResult withRecordFailed() {
		return new PartitionParentApplyResult(policyId, schemaName, tableName, parent, status, failureKind, sqlState,
				message, executedSql, plan, true, expiry, recovery);
	}

	PartitionParentApplyResult withExpiry(PartitionExpiryResult expiry) {
		return new PartitionParentApplyResult(policyId, schemaName, tableName, parent, status, failureKind, sqlState,
				message, executedSql, plan, recordFailed, expiry, recovery);
	}

	PartitionParentApplyResult withRecovery(PartitionExpiryResult recovery) {
		return new PartitionParentApplyResult(policyId, schemaName, tableName, parent, status, failureKind, sqlState,
				message, executedSql, plan, recordFailed, expiry, recovery);
	}
}
