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
	 * @return the number of partitions of one table above which the plan warns
	 *         ({@code MANY_PARTITIONS}), or {@code null} when the database has no
	 *         such concern
	 */
	default Integer manyPartitionsWarning() {
		return null;
	}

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
	 * Creates the SQL that detaches a partition. The partition stays as an ordinary
	 * table.
	 *
	 * @param parent    partitioned table
	 * @param partition partition to detach
	 * @param mode      detach mode
	 * @return the SQL
	 * @throws IllegalArgumentException when the mode is not supported
	 */
	List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode);

	/**
	 * Creates the SQL that moves a table, a partition detached earlier, to another
	 * schema, with its indexes and owned sequences.
	 *
	 * @param table      the table, with its current schema name
	 * @param schemaName schema to move it to
	 * @return the SQL
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default List<SqlOperation> archiveTable(Table table, String schemaName) {
		throw new IllegalArgumentException("Archiving a table is not supported");
	}

	/**
	 * Creates the SQL that drops a table, a partition detached earlier, without
	 * dropping objects that depend on it: the drop fails when there are any.
	 *
	 * @param table the table, with its current schema name
	 * @return the SQL
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default List<SqlOperation> dropTable(Table table) {
		throw new IllegalArgumentException("Dropping a table is not supported");
	}

	/**
	 * Creates a query that counts the rows of each range in a table, at most
	 * {@code limit} for each, in one row with one column per range.
	 *
	 * @param table     the table, a default partition
	 * @param key       resolved partition key
	 * @param bounds    RANGE bounds with typed values
	 * @param limit     most rows counted for one range, 1 or more
	 * @return the query
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default String countRows(Table table, PartitionKey key, List<PartitionBound> bounds, long limit) {
		throw new IllegalArgumentException("Counting the rows of a default partition is not supported");
	}

	/**
	 * Creates the SQL that creates a RANGE partition and moves the rows of its
	 * range out of the default partition, in one transaction. See
	 * {@code docs/development/partition-default-rows.md}.
	 *
	 * @param parent           partitioned table, with its partitioning
	 * @param partition        the new partition: its name and schema name are used
	 * @param bound            bound of the new partition, with typed values
	 * @param defaultPartition the default partition: its name and schema name are
	 *                         used
	 * @param key              resolved partition key
	 * @param columns          columns to move, in order, without generated columns
	 * @return the SQL of each step
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default DefaultRowMove.Sql moveDefaultRows(Table parent, Table partition, PartitionBound bound,
			Table defaultPartition, PartitionKey key, List<String> columns) {
		throw new IllegalArgumentException("Moving rows out of a default partition is not supported");
	}

	/**
	 * Whether a RANGE partition of this database has only an upper bound, its
	 * lower bound being the upper bound of the partition before it, as with MySQL
	 * {@code VALUES LESS THAN}. Then partitions are only added above the highest
	 * bound, period by period, and a partition up to {@code MAXVALUE} takes the
	 * place of the default partition: a new partition is made by splitting it.
	 * See {@code docs/development/partition-mysql.md}.
	 *
	 * @return {@code true} for upper bounds only
	 */
	default boolean upperBoundsOnly() {
		return false;
	}

	/**
	 * Whether a database with {@link #upperBoundsOnly()} detaches its lowest
	 * partition (whose lower bound is {@code MINVALUE}), as MySQL does. SQL Server
	 * {@code RANGE RIGHT} keeps partition 1 ({@code < lowest boundary}) and detaches
	 * from the lowest boundary up (partition 2 onward).
	 *
	 * @return {@code true} to allow detaching a {@code MINVALUE} partition
	 */
	default boolean detachesLowestUnbounded() {
		return upperBoundsOnly();
	}

	/**
	 * Whether a split of the unbounded partition only moves rows matching each new
	 * boundary (SQL Server {@code RANGE RIGHT} {@code SPLIT RANGE}), so rows are
	 * counted per bound via {@link #countRows} instead of counting the entire
	 * unbounded partition via {@link #countUnboundedRows}.
	 *
	 * @return {@code true} to count per bound
	 */
	default boolean countsSplitRowsByBound() {
		return false;
	}

	/**
	 * Creates the SQL that makes a new partition out of the partition up to
	 * {@code MAXVALUE}, for a database with {@link #upperBoundsOnly()}. The rows of
	 * the unbounded partition are moved by the database.
	 *
	 * @param parent      partitioned table, with its partitioning
	 * @param partition   the new partition: its name is used
	 * @param bound       bound of the new partition, with typed values
	 * @param unbounded   name of the partition up to {@code MAXVALUE}
	 * @param fileGroup   optional filegroup override from the policy, or {@code null}
	 * @return the SQL
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded, String fileGroup) {
		return splitUnboundedPartition(parent, partition, bound, unbounded);
	}

	/**
	 * Creates the SQL that makes a new partition out of the partition up to
	 * {@code MAXVALUE}, for a database with {@link #upperBoundsOnly()}. The rows of
	 * the unbounded partition are moved by the database.
	 *
	 * @param parent      partitioned table, with its partitioning
	 * @param partition   the new partition: its name is used
	 * @param bound       bound of the new partition, with typed values
	 * @param unbounded   name of the partition up to {@code MAXVALUE}
	 * @return the SQL
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded) {
		throw new IllegalArgumentException("Splitting a partition up to MAXVALUE is not supported");
	}

	/**
	 * Creates a query that counts the rows of the partition up to
	 * {@code MAXVALUE}, at most {@code limit}, in one row with one column, for a
	 * database with {@link #upperBoundsOnly()}: a split copies all of them.
	 *
	 * @param parent    partitioned table
	 * @param unbounded name of the partition up to {@code MAXVALUE}
	 * @param limit     most rows counted, 1 or more
	 * @return the query
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default String countUnboundedRows(Table parent, String unbounded, long limit) {
		throw new IllegalArgumentException("Counting the rows of a partition up to MAXVALUE is not supported");
	}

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

	/**
	 * @return {@code true} when a detach that was interrupted part way can be
	 *         finished with {@link DetachMode#FINALIZE}
	 */
	default boolean finishesPendingDetaches() {
		return supportedOperations().contains(PartitionOperation.DETACH_CONCURRENTLY);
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
