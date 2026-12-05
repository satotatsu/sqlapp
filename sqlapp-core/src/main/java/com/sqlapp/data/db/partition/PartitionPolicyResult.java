package com.sqlapp.data.db.partition;

import java.util.List;

/**
 * Plan of one policy.
 *
 * @param policy            policy, with defaults resolved
 * @param status            summary of the result
 * @param schemaName        schema of the resolved table, or {@code null}
 * @param tableName         resolved table, or {@code null} when not resolved
 * @param plan              plan, or {@code null} when the policy could not be
 *                          planned
 * @param issues            problems found before planning, followed by the
 *                          problems of the plan
 * @param policyFingerprint digest of the policy with its defaults resolved
 * @param stateFingerprint  digest of the observed database state: product,
 *                          version, identifier limit, table, key and partitions;
 *                          {@code null} when the table was not read
 * @param planId            digest of the two fingerprints, the base time and the
 *                          resolved periods; {@code null} without a plan
 */
public record PartitionPolicyResult(PartitionPolicy policy, Status status, String schemaName, String tableName,
		PartitionPlan plan, List<PartitionPlanIssue> issues, String policyFingerprint, String stateFingerprint,
		String planId) {

	/** Summary of a result. */
	public enum Status {
		/** Nothing to create. */
		NO_CHANGE,
		/** Partitions to create. */
		CHANGES,
		/** The table, its key or the database is not supported. */
		UNSUPPORTED,
		/** The policy or the database state did not pass the checks. */
		VALIDATION_FAILED
	}

	public PartitionPolicyResult {
		issues = issues == null ? List.of() : List.copyOf(issues);
	}
}
