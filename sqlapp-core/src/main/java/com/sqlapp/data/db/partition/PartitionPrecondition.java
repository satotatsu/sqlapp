package com.sqlapp.data.db.partition;

import java.util.Objects;

/**
 * A condition that must hold when an operation is applied.
 *
 * @param description condition
 * @param status      whether it has been checked
 */
public record PartitionPrecondition(String description, Status status) {

	/** Check status. */
	public enum Status {
		/** Checked against the database and holds. */
		CONFIRMED,
		/** Not checked yet; the operation is not applied until it is checked. */
		UNCONFIRMED,
		/**
		 * Checked by the database when the DDL runs, under the lock of the DDL, so that
		 * no change between a check and the DDL can break it. The DDL fails when it
		 * does not hold.
		 */
		ENFORCED_BY_DDL
	}

	public PartitionPrecondition {
		Objects.requireNonNull(description, "description");
		Objects.requireNonNull(status, "status");
	}

	public static PartitionPrecondition confirmed(String description) {
		return new PartitionPrecondition(description, Status.CONFIRMED);
	}

	public static PartitionPrecondition unconfirmed(String description) {
		return new PartitionPrecondition(description, Status.UNCONFIRMED);
	}

	public static PartitionPrecondition enforcedByDdl(String description) {
		return new PartitionPrecondition(description, Status.ENFORCED_BY_DDL);
	}

	/**
	 * @return {@code true} when the operation may be applied with this condition
	 */
	public boolean allowsApply() {
		return status != Status.UNCONFIRMED;
	}
}
