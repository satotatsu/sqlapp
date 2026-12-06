package com.sqlapp.data.db.partition;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * A plan approved before an apply. It is not the input of the SQL: the apply
 * plans again and runs only when the new plan, made under the run lock, matches
 * it.
 *
 * @param identity database of the plan; it must be complete
 * @param parents  approved tables
 */
public record PartitionApprovedPlan(DatabaseIdentity identity, List<ApprovedParent> parents) {

	public PartitionApprovedPlan {
		Objects.requireNonNull(identity, "identity");
		parents = parents == null ? List.of() : List.copyOf(parents);
	}

	/**
	 * @param policyId policy id
	 * @return the approved table of the policy, or {@code null}
	 */
	public ApprovedParent parent(String policyId) {
		return parents.stream().filter(p -> p.policyId().equals(policyId)).findFirst().orElse(null);
	}

	/**
	 * An approved table.
	 *
	 * @param policyId          policy id
	 * @param policyFingerprint policy fingerprint of the plan
	 * @param stateFingerprint  state fingerprint of the plan
	 * @param parent            table as found when planned
	 * @param creates           partitions to create, in order
	 */
	public record ApprovedParent(String policyId, String policyFingerprint, String stateFingerprint,
			ParentTableIdentity parent, List<ApprovedCreate> creates) {

		public ApprovedParent {
			creates = creates == null ? List.of() : List.copyOf(creates);
		}
	}

	/**
	 * An approved partition to create.
	 *
	 * @param order         order of the operation, from 1
	 * @param schemaName    schema of the partition
	 * @param name          partition name
	 * @param lower         typed lower bound, see {@link #canonical(List)}
	 * @param upper         typed upper bound, see {@link #canonical(List)}
	 * @param preconditions status of each precondition, in order
	 */
	public record ApprovedCreate(int order, String schemaName, String name, String lower, String upper,
			List<PartitionPrecondition.Status> preconditions) {

		public ApprovedCreate {
			preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
		}
	}

	/**
	 * @param plan a plan of one policy
	 * @return the partitions to create of the plan, as approved operations
	 */
	public static List<ApprovedCreate> creates(PartitionPlan plan) {
		List<ApprovedCreate> result = new ArrayList<>();
		int order = 1;
		for (PlannedPartition create : plan.creates()) {
			result.add(new ApprovedCreate(order++, create.schemaName(), create.name(),
					canonical(create.bound().lower()), canonical(create.bound().upper()),
					create.preconditions().stream().map(PartitionPrecondition::status).toList()));
		}
		return result;
	}

	/**
	 * Writes typed bound values in a stable form, such as
	 * {@code 2027-01-01T00:00+09:00} or {@code MAXVALUE}, one per key column,
	 * separated by {@code ,}.
	 *
	 * @param values typed values
	 * @return the text
	 */
	public static String canonical(List<PartitionBoundValue> values) {
		return values.stream().map(v -> switch (v.kind()) {
		case VALUE -> {
			if (v.value() == null) {
				throw new IllegalArgumentException("Partition bound value is not typed: " + v.literal());
			}
			yield v.value().toString();
		}
		default -> v.kind().name();
		}).collect(Collectors.joining(","));
	}
}
