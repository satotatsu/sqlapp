package com.sqlapp.data.db.partition;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Result of {@link PartitionApplier}.
 *
 * @param run             the run
 * @param results         result of each policy, in the order given
 * @param recordFailed    {@code true} when the end of the run could not be
 *                        recorded
 * @param connectionState state of the connection given to the apply
 */
public record PartitionApplyResult(PartitionRunInfo run, List<PartitionParentApplyResult> results,
		boolean recordFailed, ConnectionState connectionState) {

	/** State of the connection given to the apply. */
	public enum ConnectionState {
		/** Usable; the caller closes it. */
		OPEN,
		/** Discarded and closed by the apply; the caller must not use or close it. */
		DISCARDED_AND_CLOSED,
		/**
		 * Discarded, but its session could not be shown to have ended, so it was not
		 * closed: closing it could commit an open transaction with some drivers. The
		 * caller must not use or close it.
		 */
		DISCARDED
	}

	public PartitionApplyResult(PartitionRunInfo run, List<PartitionParentApplyResult> results,
			boolean recordFailed) {
		this(run, results, recordFailed, ConnectionState.OPEN);
	}

	/** Results counted as success by default. */
	public static final Set<PartitionParentApplyResult.Status> DEFAULT_SUCCESS = EnumSet.of(
			PartitionParentApplyResult.Status.APPLIED, PartitionParentApplyResult.Status.NO_CHANGE,
			PartitionParentApplyResult.Status.VERIFIED_APPLIED);

	public PartitionApplyResult {
		results = results == null ? List.of() : List.copyOf(results);
		connectionState = connectionState == null ? ConnectionState.OPEN : connectionState;
	}

	/**
	 * @return {@code true} when every table is APPLIED, NO_CHANGE or
	 *         VERIFIED_APPLIED and every record was written
	 */
	public boolean isSuccessful() {
		return isSuccessful(DEFAULT_SUCCESS);
	}

	/**
	 * @param success results counted as success, so that the exit decision can
	 *                change without changing the results
	 * @return {@code true} when every table has one of them and every record was
	 *         written
	 */
	public boolean isSuccessful(Set<PartitionParentApplyResult.Status> success) {
		return !recordFailed && results.stream()
				.allMatch(r -> !r.recordFailed() && success.contains(r.status()) && r.expiry().isSuccessful() && r.recovery().isSuccessful()
						&& r.archive().isSuccessful() && r.drop().isSuccessful());
	}

	/**
	 * @return number of tables by result, with every result present
	 */
	public Map<PartitionParentApplyResult.Status, Integer> summary() {
		Map<PartitionParentApplyResult.Status, Integer> summary = new EnumMap<>(
				PartitionParentApplyResult.Status.class);
		for (PartitionParentApplyResult.Status status : PartitionParentApplyResult.Status.values()) {
			summary.put(status, 0);
		}
		results.forEach(r -> summary.merge(r.status(), 1, Integer::sum));
		return summary;
	}
}
