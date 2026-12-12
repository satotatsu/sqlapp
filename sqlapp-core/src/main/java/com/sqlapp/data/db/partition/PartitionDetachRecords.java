package com.sqlapp.data.db.partition;

import java.io.IOException;
import java.util.List;

/**
 * The start records of concurrent detaches that earlier runs wrote, read to
 * decide whether a pending detach was started by sqlapp and may be finished.
 * Records of runs that did not finish, or whose result is not known, are read
 * as well.
 * <p>
 * A {@link PartitionRunRecorder} that can read its own records implements this
 * too; {@link PartitionApplier} then uses it.
 */
public interface PartitionDetachRecords {

	/**
	 * @param identity database of the run
	 * @param parent   partitioned table
	 * @return the started detaches of the table in the database, and the records
	 *         that could not be read
	 * @throws IOException when the records cannot be listed
	 */
	Lookup find(DatabaseIdentity identity, ParentTableIdentity parent) throws IOException;

	/**
	 * @param detaches detaches started by earlier runs
	 * @param problems records that could not be read, with the reason; while there
	 *                 are any, no pending detach is finished automatically
	 */
	record Lookup(List<StartedDetach> detaches, List<String> problems) {

		public Lookup {
			detaches = detaches == null ? List.of() : List.copyOf(detaches);
			problems = problems == null ? List.of() : List.copyOf(problems);
		}
	}

	/**
	 * A detach as its run recorded it before the DDL.
	 *
	 * @param source   where the record is, such as a file
	 * @param runId    run
	 * @param mode     mode of the detach, such as {@code CONCURRENTLY}
	 * @param status   last recorded status, such as {@code STARTED} or
	 *                 {@code PENDING_DETACH}
	 * @param parentId identifier of the partitioned table
	 * @param target   the partition
	 */
	record StartedDetach(String source, String runId, String mode, String status, long parentId,
			PartitionRunRecorder.DetachTarget target) {
	}
}
