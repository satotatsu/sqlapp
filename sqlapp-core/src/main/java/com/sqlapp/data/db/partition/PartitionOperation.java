package com.sqlapp.data.db.partition;

/**
 * A partition maintenance operation, used to report what a dialect can do.
 */
public enum PartitionOperation {
	/** Create a RANGE partition. */
	CREATE_RANGE,
	/**
	 * Create a RANGE partition and move the rows of its range out of the default
	 * partition in the same transaction.
	 */
	CREATE_RANGE_MOVING_DEFAULT_ROWS,
	/** Create a RANGE partition whose bound uses MINVALUE or MAXVALUE. */
	CREATE_RANGE_UNBOUNDED,
	/** Create a LIST partition. */
	CREATE_LIST,
	/** Create a HASH partition. */
	CREATE_HASH,
	/** Create a default partition. */
	CREATE_DEFAULT,
	/** Detach a partition. */
	DETACH,
	/** Detach a partition without blocking the parent. */
	DETACH_CONCURRENTLY,
	/** Move a detached table to another schema. */
	ARCHIVE_TABLE,
	/** Drop a detached table. */
	DROP_TABLE
}
