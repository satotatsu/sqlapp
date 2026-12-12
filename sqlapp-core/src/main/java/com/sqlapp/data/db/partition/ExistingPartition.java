package com.sqlapp.data.db.partition;

import java.util.Objects;

/**
 * A partition that exists in the database.
 *
 * @param schemaName    schema of the partition, or {@code null}
 * @param name          partition name
 * @param bound         bound as read from the database, may be untyped
 * @param kind          kind of the table
 * @param detachPending {@code true} when a concurrent detach of the partition
 *                      was interrupted and is pending
 */
public record ExistingPartition(String schemaName, String name, PartitionBound bound, Kind kind,
		boolean detachPending) {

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
	 * A partition without a pending detach.
	 */
	public ExistingPartition(String schemaName, String name, PartitionBound bound, Kind kind) {
		this(schemaName, name, bound, kind, false);
	}

	/**
	 * A partition that is an ordinary table.
	 */
	public ExistingPartition(String schemaName, String name, PartitionBound bound) {
		this(schemaName, name, bound, Kind.TABLE, false);
	}
}
