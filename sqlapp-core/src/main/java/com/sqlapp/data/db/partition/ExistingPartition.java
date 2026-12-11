package com.sqlapp.data.db.partition;

import java.util.Objects;

/**
 * A partition that exists in the database.
 *
 * @param schemaName schema of the partition, or {@code null}
 * @param name       partition name
 * @param bound      bound as read from the database, may be untyped
 * @param kind       kind of the table
 */
public record ExistingPartition(String schemaName, String name, PartitionBound bound, Kind kind) {

	/** Kind of the table of a partition. */
	public enum Kind {
		/** An ordinary table. */
		TABLE,
		/** A partitioned table: a partition with partitions of its own. */
		PARTITIONED_TABLE,
		/** A foreign table. */
		FOREIGN_TABLE
	}

	public ExistingPartition {
		Objects.requireNonNull(name, "name");
		Objects.requireNonNull(bound, "bound");
		kind = kind == null ? Kind.TABLE : kind;
	}

	/**
	 * A partition that is an ordinary table.
	 */
	public ExistingPartition(String schemaName, String name, PartitionBound bound) {
		this(schemaName, name, bound, Kind.TABLE);
	}
}
