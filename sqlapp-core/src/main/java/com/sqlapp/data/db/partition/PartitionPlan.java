package com.sqlapp.data.db.partition;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Result of {@link PartitionPlanner} for one policy. It applies nothing.
 *
 * @param policy             policy
 * @param now                time the plan was made for
 * @param currentPeriodStart start of the current period, in local wall time of
 *                           the policy time zone
 * @param key                resolved partition key, or {@code null} when the
 *                           key is not supported
 * @param stopped            {@code true} when nothing is planned for the table,
 *                           because the key is not supported or the existing
 *                           partitions cannot be checked safely
 * @param creates            partitions to create
 * @param retentionBoundary  partitions whose upper bound is at or before this
 *                           value are expired, or {@code null} without
 *                           retention
 * @param expired            partitions older than the retention
 * @param detaches           expired partitions to detach in this run, in order,
 *                           when the policy has an expiry operation
 * @param expiryDeferred     expired partitions left for later runs by
 *                           {@link PartitionExpiry#maxPerRun()}
 * @param issues             problems found
 * @param finalizes          pending detaches to finish before anything else,
 *                           when the policy finalizes them; they count toward
 *                           {@link PartitionExpiry#maxPerRun()}
 */
public record PartitionPlan(PartitionPolicy policy, Instant now, LocalDateTime currentPeriodStart,
		PartitionKey key, boolean stopped, List<PlannedPartition> creates, PartitionBoundValue retentionBoundary,
		List<PlannedPartition> expired, List<PlannedPartition> detaches, int expiryDeferred,
		List<PartitionPlanIssue> issues, List<PlannedPartition> finalizes) {

	public PartitionPlan {
		finalizes = finalizes == null ? List.of() : List.copyOf(finalizes);
		creates = creates == null ? List.of() : List.copyOf(creates);
		expired = expired == null ? List.of() : List.copyOf(expired);
		detaches = detaches == null ? List.of() : List.copyOf(detaches);
		issues = issues == null ? List.of() : List.copyOf(issues);
	}

	/**
	 * @return the key column, or the column of an expression key, or
	 *         {@code null}
	 */
	public String keyColumn() {
		return key == null ? null : key.columnName();
	}

	/**
	 * @return value class of the key, or {@code null}
	 */
	public Class<?> keyClass() {
		return key == null ? null : key.valueClass();
	}

	/**
	 * @return {@code true} when an error stopped some operations
	 */
	public boolean hasErrors() {
		return issues.stream().anyMatch(PartitionPlanIssue::isError);
	}

	/**
	 * @return {@code true} when nothing is to be created and nothing expired
	 */
	public boolean isEmpty() {
		return creates.isEmpty() && expired.isEmpty() && detaches.isEmpty() && finalizes.isEmpty();
	}
}
