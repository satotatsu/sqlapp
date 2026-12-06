package com.sqlapp.data.db.partition;

import java.util.Objects;

/**
 * A partition that exists in the database.
 *
 * @param schemaName schema of the partition, or {@code null}
 * @param name       partition name
 * @param bound      bound as read from the database, may be untyped
 */
public record ExistingPartition(String schemaName, String name, PartitionBound bound) {

	public ExistingPartition {
		Objects.requireNonNull(name, "name");
		Objects.requireNonNull(bound, "bound");
	}
}
