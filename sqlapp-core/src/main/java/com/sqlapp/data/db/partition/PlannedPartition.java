package com.sqlapp.data.db.partition;

import java.time.LocalDateTime;
import java.util.List;

import com.sqlapp.data.db.sql.SqlOperation;

/**
 * A partition to create, or an expired partition.
 *
 * @param schemaName    schema of the partition, or {@code null}
 * @param name          partition name
 * @param bound         bound, with typed values
 * @param periodStart   start of the period in local wall time of the policy
 *                      time zone, or {@code null} for an expired partition
 * @param sql           SQL to apply in order, empty when nothing is applied or
 *                      the dialect cannot do it
 * @param transactional {@code true} when the SQL can run in a transaction
 * @param preconditions conditions that must hold when the SQL is applied
 */
public record PlannedPartition(String schemaName, String name, PartitionBound bound, LocalDateTime periodStart,
		List<SqlOperation> sql, boolean transactional, List<PartitionPrecondition> preconditions) {

	public PlannedPartition {
		sql = sql == null ? List.of() : List.copyOf(sql);
		preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
	}

	/**
	 * @return {@code true} when there is SQL and every precondition is confirmed.
	 *         A plan does not confirm preconditions, so this is {@code false} for
	 *         an operation with a precondition until it is checked.
	 */
	public boolean isReady() {
		return !sql.isEmpty()
				&& preconditions.stream().allMatch(p -> p.status() == PartitionPrecondition.Status.CONFIRMED);
	}
}
