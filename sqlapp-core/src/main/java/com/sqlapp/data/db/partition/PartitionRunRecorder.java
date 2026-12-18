package com.sqlapp.data.db.partition;

import java.io.IOException;
import java.util.List;

/**
 * Keeps the record of an apply. A record that cannot be written stops the apply
 * before any DDL; a record that cannot be written after a commit is reported
 * apart from the result in the database.
 */
public interface PartitionRunRecorder {

	/**
	 * Records that the run started. Nothing is applied when it fails.
	 */
	void start(PartitionRunInfo run) throws IOException;

	/**
	 * Records that the DDL of a table is about to run. The DDL does not run when it
	 * fails.
	 */
	void parentStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent) throws IOException;

	/**
	 * Records that the expiry operations of a table are about to run, with the
	 * tables they are for as found under the run lock. The DDL does not run when it
	 * fails.
	 */
	void expiryStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent,
			List<DetachTarget> targets) throws IOException;

	/**
	 * Records that a pending detach is about to be finished, with the start records
	 * it was matched with. The DDL does not run when it fails.
	 */
	void recoveryStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent,
			DetachTarget target, List<PartitionDetachRecords.StartedDetach> matched) throws IOException;

	/**
	 * A partition about to be detached.
	 *
	 * @param schemaName schema of the partition
	 * @param name       partition name
	 * @param id         identifier of the partition (PostgreSQL OID)
	 * @param lower      typed lower bound, see
	 *                   {@link PartitionApprovedPlan#canonical}
	 * @param upper      typed upper bound
	 */
	record DetachTarget(String schemaName, String name, long id, String lower, String upper) {
	}

	/**
	 * Records that a detached table is about to be archived or dropped, after it
	 * was checked under the locks. The DDL does not run when it fails.
	 *
	 * @param result    result of the table so far: its creation, expiry and the
	 *                  finish of a pending detach, with the plan
	 * @param operation the archive or drop
	 */
	void retireStarted(PartitionRunInfo run, PartitionParentApplyResult result, ParentTableIdentity parent,
			PartitionRetirement.Operation operation) throws IOException;

	/**
	 * Records the result of a table, with its expiry operations.
	 */
	void parentFinished(PartitionRunInfo run, PartitionParentApplyResult result) throws IOException;

	/**
	 * Records the result of the run.
	 */
	void finish(PartitionApplyResult result) throws IOException;
}
