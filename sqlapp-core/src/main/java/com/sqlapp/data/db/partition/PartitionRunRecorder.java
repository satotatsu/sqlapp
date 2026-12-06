package com.sqlapp.data.db.partition;

import java.io.IOException;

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
	 * Records that the DDL of a table is about to run. The DDL does not run when
	 * it fails.
	 */
	void parentStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent)
			throws IOException;

	/**
	 * Records the result of a table.
	 */
	void parentFinished(PartitionRunInfo run, PartitionParentApplyResult result) throws IOException;

	/**
	 * Records the result of the run.
	 */
	void finish(PartitionApplyResult result) throws IOException;
}
