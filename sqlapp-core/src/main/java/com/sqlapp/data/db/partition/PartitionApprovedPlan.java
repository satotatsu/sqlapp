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
	 * @param operations        operations, in order: the partitions to create, then
	 *                          the partitions to detach
	 */
	public record ApprovedParent(String policyId, String policyFingerprint, String stateFingerprint,
			ParentTableIdentity parent, List<ApprovedOperation> operations) {

		public ApprovedParent {
			operations = operations == null ? List.of() : List.copyOf(operations);
		}
	}

	/** Operation of a plan. */
	public enum Operation {
		CREATE_PARTITION, DETACH_PARTITION, FINALIZE_PARTITION
	}

	/**
	 * An approved operation.
	 *
	 * @param operation     operation
	 * @param order         order of the operation in its kind, from 1
	 * @param schemaName    schema of the partition
	 * @param name          partition name
	 * @param lower         typed lower bound, see {@link #canonical(List)}
	 * @param upper         typed upper bound, see {@link #canonical(List)}
	 * @param preconditions status of each precondition, in order
	 */
	public record ApprovedOperation(Operation operation, int order, String schemaName, String name, String lower,
			String upper, List<PartitionPrecondition.Status> preconditions) {

		public ApprovedOperation {
			preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
		}
	}

	/**
	 * @param plan a plan of one policy
	 * @return the operations of the plan, as approved operations, in the order they
	 *         run: the pending detaches to finish, the partitions to create, then
	 *         the partitions to detach
	 */
	public static List<ApprovedOperation> operations(PartitionPlan plan) {
		List<ApprovedOperation> result = new ArrayList<>(finalizes(plan));
		result.addAll(creates(plan));
		int order = 1;
		for (PlannedPartition detach : plan.detaches()) {
			result.add(operation(Operation.DETACH_PARTITION, order++, detach));
		}
		return result;
	}

	/**
	 * @param plan a plan of one policy
	 * @return the pending detaches to finish of the plan, as approved operations
	 */
	public static List<ApprovedOperation> finalizes(PartitionPlan plan) {
		List<ApprovedOperation> result = new ArrayList<>();
		int order = 1;
		for (PlannedPartition finalize : plan.finalizes()) {
			result.add(operation(Operation.FINALIZE_PARTITION, order++, finalize));
		}
		return result;
	}

	/**
	 * @param plan a plan of one policy
	 * @return the partitions to detach of the plan, as approved operations
	 */
	public static List<ApprovedOperation> detaches(PartitionPlan plan) {
		return detaches(plan.detaches());
	}

	/**
	 * @param detaches partitions to detach, in order
	 * @return them as approved operations
	 */
	public static List<ApprovedOperation> detaches(List<PlannedPartition> detaches) {
		List<ApprovedOperation> result = new ArrayList<>();
		int order = 1;
		for (PlannedPartition detach : detaches) {
			result.add(operation(Operation.DETACH_PARTITION, order++, detach));
		}
		return result;
	}

	/**
	 * @param plan a plan of one policy
	 * @return the partitions to create of the plan, as approved operations
	 */
	public static List<ApprovedOperation> creates(PartitionPlan plan) {
		List<ApprovedOperation> result = new ArrayList<>();
		int order = 1;
		for (PlannedPartition create : plan.creates()) {
			result.add(operation(Operation.CREATE_PARTITION, order++, create));
		}
		return result;
	}

	private static ApprovedOperation operation(Operation operation, int order, PlannedPartition partition) {
		return new ApprovedOperation(operation, order, partition.schemaName(), partition.name(),
				canonical(partition.bound().lower()), canonical(partition.bound().upper()),
				partition.preconditions().stream().map(PartitionPrecondition::status).toList());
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
