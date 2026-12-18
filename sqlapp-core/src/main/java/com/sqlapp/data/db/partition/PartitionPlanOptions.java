package com.sqlapp.data.db.partition;

import java.time.Instant;

import com.sqlapp.data.db.dialect.Dialect;

/**
 * Options of {@link PartitionMaintenance#plan}.
 *
 * @param dialect     dialect of the database, or {@code null} to use the
 *                    dialect of the catalog
 * @param environment observed facts about the database, or {@code null} when
 *                    not observed; unknown facts are reported, not guessed
 * @param baseTime    time every policy is planned for, or {@code null} to take
 *                    the current time once at the start
 * @param defaultRows reads default partitions, to find rows of new partitions
 *                    in them, or {@code null}: the plan then only warns that a
 *                    default partition exists
 * @param keys        resolves expression partition keys, or {@code null}: an
 *                    expression key is then not supported
 */
public record PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime,
		DefaultPartitionRows.Reader defaultRows, PartitionKey.Resolver keys) {

	/**
	 * Options without a resolver of expression keys.
	 */
	public PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime,
			DefaultPartitionRows.Reader defaultRows) {
		this(dialect, environment, baseTime, defaultRows, null);
	}

	/**
	 * Options without a reader of default partitions.
	 */
	public PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime) {
		this(dialect, environment, baseTime, null);
	}

	public static PartitionPlanOptions defaults() {
		return new PartitionPlanOptions(null, null, null);
	}
}
