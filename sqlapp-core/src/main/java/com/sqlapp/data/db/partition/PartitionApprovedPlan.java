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

		/**
		 * @return the operations on partitions: finishes, creations and detaches
		 */
		public List<ApprovedOperation> partitionOperations() {
			return operations.stream().filter(o -> !o.operation().isRetirement()).toList();
		}

		/**
		 * @return the archives and drops of detached tables
		 */
		public List<ApprovedOperation> retirementOperations() {
			return operations.stream().filter(o -> o.operation().isRetirement()).toList();
		}
	}

	/** Operation of a plan. */
	public enum Operation {
		CREATE_PARTITION,
		/** Create a partition and move the rows of its range out of the default partition. */
		CREATE_PARTITION_MOVING_DEFAULT_ROWS, DETACH_PARTITION, FINALIZE_PARTITION, ARCHIVE_TABLE, DROP_TABLE;

		/**
		 * @return {@code true} for a creation of a partition
		 */
		public boolean isCreate() {
			return this == CREATE_PARTITION || this == CREATE_PARTITION_MOVING_DEFAULT_ROWS;
		}

		/**
		 * @param partition a partition to create
		 * @return the operation of its creation
		 */
		public static Operation ofCreate(PlannedPartition partition) {
			return partition.defaultRowMove() != null ? CREATE_PARTITION_MOVING_DEFAULT_ROWS : CREATE_PARTITION;
		}

		/**
		 * @return {@code true} for an archive or a drop of a detached table
		 */
		public boolean isRetirement() {
			return this == ARCHIVE_TABLE || this == DROP_TABLE;
		}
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
	 * @param tableId       identifier of the table, for an archive or a drop;
	 *                      otherwise {@code null}
	 */
	public record ApprovedOperation(Operation operation, int order, String schemaName, String name, String lower,
			String upper, List<PartitionPrecondition.Status> preconditions, Long tableId) {
		public ApprovedOperation {
			preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
		}

		/**
		 * An operation on a partition.
		 */
		public ApprovedOperation(Operation operation, int order, String schemaName, String name, String lower,
				String upper, List<PartitionPrecondition.Status> preconditions) {
			this(operation, order, schemaName, name, lower, upper, preconditions, null);
		}
	}

	/**
	 * @param plan archive and drop of one table
	 * @return them as approved operations, in the order they run
	 */
	public static List<ApprovedOperation> retirements(PartitionRetirement.Plan plan) {
		List<ApprovedOperation> result = new ArrayList<>();
		for (PartitionRetirement.Operation operation : plan.operations()) {
			result.add(new ApprovedOperation(
					operation.action() == PartitionExpiry.Action.ARCHIVE ? Operation.ARCHIVE_TABLE : Operation.DROP_TABLE,
					operation.order(), operation.schemaName(), operation.name(), operation.lower(), operation.upper(),
					List.of(), operation.tableId()));
		}
		return result;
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
			result.add(operation(Operation.ofCreate(create), order++, create));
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
