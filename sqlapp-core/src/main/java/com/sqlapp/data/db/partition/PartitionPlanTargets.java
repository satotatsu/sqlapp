package com.sqlapp.data.db.partition;

import java.util.Map;

/**
 * Database and tables a plan was made for, as read through the connection of
 * the plan. They are written with the plan so that an apply can check that it
 * talks to the same database and tables.
 *
 * @param identity database identity
 * @param parents  partitioned table of each policy id
 * @param retirements archive and drop of the detached tables of each policy
 *                 id, read from the run records and the database
 */
public record PartitionPlanTargets(DatabaseIdentity identity, Map<String, ParentTableIdentity> parents,
		Map<String, PartitionRetirement.Plan> retirements) {

	/** Nothing is known. */
	public static final PartitionPlanTargets UNKNOWN = new PartitionPlanTargets(DatabaseIdentity.UNKNOWN, Map.of(), Map.of());

	public PartitionPlanTargets {
		identity = identity == null ? DatabaseIdentity.UNKNOWN : identity;
		parents = parents == null ? Map.of() : Map.copyOf(parents);
		retirements = retirements == null ? Map.of() : Map.copyOf(retirements);
	}

	/**
	 * Targets without archive and drop.
	 */
	public PartitionPlanTargets(DatabaseIdentity identity, Map<String, ParentTableIdentity> parents) {
		this(identity, parents, null);
	}

	/**
	 * @return {@code true} when the archive or drop of a table has an error
	 */
	public boolean hasRetirementErrors() {
		return retirements.values().stream().anyMatch(PartitionRetirement.Plan::hasErrors);
	}
}
