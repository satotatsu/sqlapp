package com.sqlapp.data.db.partition;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Result of {@link PartitionMaintenance#plan}. It applies nothing.
 *
 * @param baseTime    time every policy was planned for
 * @param environment observed facts about the database
 * @param results     result of each policy, in the order given
 */
public record PartitionMaintenanceResult(Instant baseTime, PartitionEnvironment environment,
		List<PartitionPolicyResult> results) {

	public PartitionMaintenanceResult {
		results = results == null ? List.of() : List.copyOf(results);
	}

	/**
	 * @return number of policies by status, with every status present
	 */
	public Map<PartitionPolicyResult.Status, Integer> summary() {
		Map<PartitionPolicyResult.Status, Integer> summary = new EnumMap<>(PartitionPolicyResult.Status.class);
		for (PartitionPolicyResult.Status status : PartitionPolicyResult.Status.values()) {
			summary.put(status, 0);
		}
		results.forEach(r -> summary.merge(r.status(), 1, Integer::sum));
		return summary;
	}

	/**
	 * @return {@code true} when every policy is NO_CHANGE or CHANGES
	 */
	public boolean isSuccessful() {
		return results.stream().allMatch(r -> r.status() == PartitionPolicyResult.Status.NO_CHANGE
				|| r.status() == PartitionPolicyResult.Status.CHANGES);
	}
}
