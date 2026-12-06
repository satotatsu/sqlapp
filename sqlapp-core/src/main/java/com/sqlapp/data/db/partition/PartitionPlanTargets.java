package com.sqlapp.data.db.partition;

import java.util.Map;

/**
 * Database and tables a plan was made for, as read through the connection of
 * the plan. They are written with the plan so that an apply can check that it
 * talks to the same database and tables.
 *
 * @param identity database identity
 * @param parents  partitioned table of each policy id
 */
public record PartitionPlanTargets(DatabaseIdentity identity, Map<String, ParentTableIdentity> parents) {

	/** Nothing is known. */
	public static final PartitionPlanTargets UNKNOWN = new PartitionPlanTargets(DatabaseIdentity.UNKNOWN, Map.of());

	public PartitionPlanTargets {
		identity = identity == null ? DatabaseIdentity.UNKNOWN : identity;
		parents = parents == null ? Map.of() : Map.copyOf(parents);
	}
}
