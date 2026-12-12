package com.sqlapp.data.db.partition;

import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Table;

/**
 * Creates the SQL of partition maintenance for one database.
 * <p>
 * Each dialect that supports partition maintenance returns an implementation
 * from {@link com.sqlapp.data.db.dialect.Dialect#createPartitionDdlFactory()}.
 * The operations it can do on the dialect version are given by
 * {@link #supportedOperations()}, so that a plan can report what is not
 * supported instead of failing at run time.
 * </p>
 */
public interface PartitionDdlFactory {

	/**
	 * @return the operations supported on this dialect version
	 */
	Set<PartitionOperation> supportedOperations();

	/**
	 * Creates the SQL that adds an empty partition. Indexes and constraints of the
	 * parent are left to the database.
	 *
	 * @param parent    partitioned table, with its partitioning
	 * @param partition the new partition: its name and schema name are used
	 * @param bound     bound of the new partition. Values may be typed or keep
	 *                  their literal.
	 * @return the SQL
	 * @throws IllegalArgumentException when the bound does not fit the parent or
	 *                                  the operation is not supported
	 */
	List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound);

	/**
	 * Creates the SQL that detaches a partition. The partition stays as an
	 * ordinary table.
	 *
	 * @param parent    partitioned table
	 * @param partition partition to detach
	 * @param mode      detach mode
	 * @return the SQL
	 * @throws IllegalArgumentException when the mode is not supported
	 */
	List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode);

	/**
	 * @return {@code true} when the SQL of {@link #createPartition} can run in a
	 *         transaction
	 */
	default boolean isCreateTransactional() {
		return true;
	}

	/**
	 * @param mode detach mode
	 * @return {@code true} when the detach SQL must run outside a transaction
	 */
	default boolean requiresNoTransaction(DetachMode mode) {
		return false;
	}

	/** Detach mode. */
	enum DetachMode {
		/** Detach in the current transaction. */
		NORMAL,
		/** Detach without blocking readers and writers of the parent, if supported. */
		CONCURRENTLY,
		/** Finish a concurrent detach that was interrupted, if supported. */
		FINALIZE
	}
}
