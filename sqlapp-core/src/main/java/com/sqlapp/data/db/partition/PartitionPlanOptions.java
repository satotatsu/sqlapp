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
 */
public record PartitionPlanOptions(Dialect dialect, PartitionEnvironment environment, Instant baseTime) {

	public static PartitionPlanOptions defaults() {
		return new PartitionPlanOptions(null, null, null);
	}
}
