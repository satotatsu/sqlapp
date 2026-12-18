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
 * @param defaultRowMove the move of rows out of the default partition with the
 *                      creation, or {@code null}; {@code sql} is then the SQL
 *                      of its steps
 */
public record PlannedPartition(String schemaName, String name, PartitionBound bound, LocalDateTime periodStart,
		List<SqlOperation> sql, boolean transactional, List<PartitionPrecondition> preconditions,
		DefaultRowMove defaultRowMove) {

	public PlannedPartition {
		sql = sql == null ? List.of() : List.copyOf(sql);
		preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
	}

	/**
	 * A partition without a move of rows.
	 */
	public PlannedPartition(String schemaName, String name, PartitionBound bound, LocalDateTime periodStart,
			List<SqlOperation> sql, boolean transactional, List<PartitionPrecondition> preconditions) {
		this(schemaName, name, bound, periodStart, sql, transactional, preconditions, null);
	}

	/**
	 * @return {@code true} when there is SQL and every precondition is
	 *         {@link PartitionPrecondition.Status#CONFIRMED CONFIRMED} or
	 *         {@link PartitionPrecondition.Status#ENFORCED_BY_DDL ENFORCED_BY_DDL}.
	 *         It does not promise success: permissions, the connection and timeouts
	 *         are checked when the operation is applied.
	 */
	public boolean isReady() {
		return !sql.isEmpty() && preconditions.stream().allMatch(PartitionPrecondition::allowsApply);
	}
}
