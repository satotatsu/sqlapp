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

	/**
	 * Reads what earlier runs recorded about the tables sqlapp detached from a
	 * partitioned table, and about their archive and drop, to decide which tables
	 * may be archived or dropped. The default reads nothing, so nothing is archived
	 * or dropped.
	 *
	 * @param identity database of the run
	 * @param parent   partitioned table
	 * @return the history
	 * @throws IOException when the records cannot be listed
	 */
	default History history(DatabaseIdentity identity, ParentTableIdentity parent) throws IOException {
		return new History(List.of(), List.of(), List.of(
				"The records cannot be read for archive and drop: " + getClass().getName()));
	}

	/**
	 * @param detached tables whose detach sqlapp confirmed, one entry per record
	 * @param events   archives and drops that earlier runs started
	 * @param problems records that could not be read, with the reason; while there
	 *                 are any, nothing is archived or dropped
	 */
	record History(List<DetachedTable> detached, List<RetireEvent> events, List<String> problems) {
		public History {
			detached = detached == null ? List.of() : List.copyOf(detached);
			events = events == null ? List.of() : List.copyOf(events);
			problems = problems == null ? List.of() : List.copyOf(problems);
		}
	}

	/**
	 * A table whose detach, or the finish of its pending detach, sqlapp confirmed.
	 *
	 * @param source     where the record is, such as a file
	 * @param runId      run that confirmed it
	 * @param parentId   identifier of the partitioned table
	 * @param target     the table as it was a partition
	 * @param detachedAt time the run confirmed the detach, or {@code null} when the
	 *                   record does not have it
	 */
	record DetachedTable(String source, String runId, long parentId, PartitionRunRecorder.DetachTarget target,
			java.time.Instant detachedAt) {
	}

	/**
	 * An archive or a drop of a table that a run started.
	 *
	 * @param source    where the record is
	 * @param runId     run
	 * @param operation {@code ARCHIVE} or {@code DROP}
	 * @param status    last recorded status of the table: {@code STARTED},
	 *                  {@code APPLIED}, {@code VERIFIED_APPLIED}, or another status
	 *                  of {@link PartitionExpiryResult.Status}
	 * @param tableId   identifier of the table
	 */
	record RetireEvent(String source, String runId, String operation, String status, long tableId) {
	}
}
