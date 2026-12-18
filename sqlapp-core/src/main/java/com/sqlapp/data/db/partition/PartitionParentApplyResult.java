package com.sqlapp.data.db.partition;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
 * @param recovery     result of finishing a pending detach, run before
 *                     anything else
 * @param archive      result of moving tables detached in earlier runs to the
 *                     archive schema, run after the expiry operations
 * @param drop         result of dropping tables detached in earlier runs, run
 *                     after the archive
 * @param movedRows    rows moved out of the default partition into each new
 *                     partition, by {@code schema.name} of the partition, as
 *                     counted by the statement that moved them; only for a
 *                     committed creation
 */
public record PartitionParentApplyResult(String policyId, String schemaName, String tableName,
		ParentTableIdentity parent, Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
		String message, List<String> executedSql, PartitionPolicyResult plan, boolean recordFailed,
		PartitionExpiryResult expiry, PartitionExpiryResult recovery, PartitionExpiryResult archive,
		PartitionExpiryResult drop, Map<String, Long> movedRows) {

	/** Result of a table. */
	public enum Status {
		/** The partitions were created and committed. */
		APPLIED,
		/** Nothing to create. */
		NO_CHANGE,
		/** Not applied: the plan, a precondition, a permission or an approval did not allow it. */
		NOT_APPLIED,
		/**
		 * Not applied: the plan moves rows out of the default partition, which the
		 * apply does not allow.
		 */
		NOT_ALLOWED,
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
		/** The commit result was not known, and the database was then found unchanged. */
		VERIFIED_NOT_APPLIED,
		/** The commit result was not known, and the database is in neither state. */
		NEEDS_REVIEW
	}

	public PartitionParentApplyResult {
		executedSql = executedSql == null ? List.of() : List.copyOf(executedSql);
		expiry = expiry == null ? PartitionExpiryResult.NONE : expiry;
		recovery = recovery == null ? PartitionExpiryResult.NONE : recovery;
		archive = archive == null ? PartitionExpiryResult.NONE : archive;
		drop = drop == null ? PartitionExpiryResult.NONE : drop;
		movedRows = movedRows == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(movedRows));
	}

	/**
	 * A result without moved rows.
	 */
	public PartitionParentApplyResult(String policyId, String schemaName, String tableName,
			ParentTableIdentity parent, Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
			String message, List<String> executedSql, PartitionPolicyResult plan, boolean recordFailed,
			PartitionExpiryResult expiry, PartitionExpiryResult recovery, PartitionExpiryResult archive,
			PartitionExpiryResult drop) {
		this(policyId, schemaName, tableName, parent, status, failureKind, sqlState, message, executedSql, plan,
				recordFailed, expiry, recovery, archive, drop, null);
	}

	/**
	 * A result without archive and drop.
	 */
	public PartitionParentApplyResult(String policyId, String schemaName, String tableName,
			ParentTableIdentity parent, Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
			String message, List<String> executedSql, PartitionPolicyResult plan, boolean recordFailed,
			PartitionExpiryResult expiry, PartitionExpiryResult recovery) {
		this(policyId, schemaName, tableName, parent, status, failureKind, sqlState, message, executedSql, plan,
				recordFailed, expiry, recovery, null, null);
	}

	/**
	 * A result without a recovery.
	 */
	public PartitionParentApplyResult(String policyId, String schemaName, String tableName,
			ParentTableIdentity parent, Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
			String message, List<String> executedSql, PartitionPolicyResult plan, boolean recordFailed,
			PartitionExpiryResult expiry) {
		this(policyId, schemaName, tableName, parent, status, failureKind, sqlState, message, executedSql, plan,
				recordFailed, expiry, null, null, null);
	}

	/**
	 * A result without expiry operations.
	 */
	public PartitionParentApplyResult(String policyId, String schemaName, String tableName,
			ParentTableIdentity parent, Status status, PartitionApplySupport.FailureKind failureKind, String sqlState,
			String message, List<String> executedSql, PartitionPolicyResult plan, boolean recordFailed) {
		this(policyId, schemaName, tableName, parent, status, failureKind, sqlState, message, executedSql, plan,
				recordFailed, null, null, null, null);
	}

	PartitionParentApplyResult withMovedRows(Map<String, Long> movedRows) {
		return new PartitionParentApplyResult(policyId, schemaName, tableName, parent, status, failureKind, sqlState,
				message, executedSql, plan, recordFailed, expiry, recovery, archive, drop, movedRows);
	}

	PartitionParentApplyResult withRecordFailed() {
		return new PartitionParentApplyResult(policyId, schemaName, tableName, parent, status, failureKind, sqlState,
				message, executedSql, plan, true, expiry, recovery, archive, drop, movedRows);
	}

	PartitionParentApplyResult withExpiry(PartitionExpiryResult expiry) {
		return new PartitionParentApplyResult(policyId, schemaName, tableName, parent, status, failureKind, sqlState,
				message, executedSql, plan, recordFailed, expiry, recovery, archive, drop, movedRows);
	}

	PartitionParentApplyResult withRetirement(PartitionExpiryResult archive, PartitionExpiryResult drop) {
		return new PartitionParentApplyResult(policyId, schemaName, tableName, parent, status, failureKind, sqlState,
				message, executedSql, plan, recordFailed, expiry, recovery, archive, drop, movedRows);
	}

	PartitionParentApplyResult withRecovery(PartitionExpiryResult recovery) {
		return new PartitionParentApplyResult(policyId, schemaName, tableName, parent, status, failureKind, sqlState,
				message, executedSql, plan, recordFailed, expiry, recovery, archive, drop, movedRows);
	}
}
