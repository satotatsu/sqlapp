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
		/** Not checked yet; it must be checked before the operation is applied. */
		UNCONFIRMED
	}

	public PartitionPrecondition {
		Objects.requireNonNull(description, "description");
		Objects.requireNonNull(status, "status");
	}

	public static PartitionPrecondition unconfirmed(String description) {
		return new PartitionPrecondition(description, Status.UNCONFIRMED);
	}
}
