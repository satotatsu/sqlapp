package com.sqlapp.data.db.partition;

/**
 * An apply could not start or continue safely. Nothing was applied after the
 * point given in the message.
 */
public class PartitionApplyException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public PartitionApplyException(String message, Throwable cause) {
		super(message, cause);
	}
}
