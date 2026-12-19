/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.partition;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionOperation;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;

/**
 * The SQL of partition maintenance on MySQL 8.0 and later. A RANGE partition
 * has only an upper bound, so partitions are added above the highest bound, and
 * a partition up to {@code MAXVALUE} is split. Each statement commits on its
 * own. See {@code docs/development/partition-mysql.md}.
 */
public class MySqlPartitionDdlFactory implements PartitionDdlFactory {

	/** Partitions of one table above which the plan warns. */
	public static final int MANY_PARTITIONS_WARNING = 1000;

	@Override
	public Integer manyPartitionsWarning() {
		return MANY_PARTITIONS_WARNING;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS,
				PartitionOperation.DETACH, PartitionOperation.ARCHIVE_TABLE, PartitionOperation.DROP_TABLE);
	}

	/**
	 * Every statement of a detach commits on its own, so a detach runs one
	 * statement at a time under the session lock, and an interrupted one is
	 * finished from the run records ({@link DetachMode#FINALIZE}).
	 */
	@Override
	public boolean requiresNoTransaction(DetachMode mode) {
		return true;
	}

	@Override
	public boolean finishesPendingDetaches() {
		return true;
	}

	@Override
	public boolean upperBoundsOnly() {
		return true;
	}

	@Override
	public boolean isCreateTransactional() {
		return false;
	}

	/**
	 * {@code ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION}: writes
	 * go on while the partition is added.
	 */
	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		String sql = "ALTER TABLE " + name(parent) + " ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION ("
				+ definition(parent, partition.getName(), bound) + ")";
		return List.of(new SqlOperation(sql, SqlType.ADD_PARTITION, partition));
	}

	/**
	 * {@code REORGANIZE PARTITION} of the partition up to {@code MAXVALUE} into the
	 * new partition and itself. It copies every row of that partition and needs
	 * {@code LOCK=SHARED}: writes wait while it runs.
	 */
	@Override
	public List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded) {
		String sql = "ALTER TABLE " + name(parent) + " LOCK=SHARED, REORGANIZE PARTITION " + quote(unbounded)
				+ " INTO (" + definition(parent, partition.getName(), bound) + ", PARTITION " + quote(unbounded)
				+ " VALUES LESS THAN (MAXVALUE))";
		return List.of(new SqlOperation(sql, SqlType.ADD_PARTITION, partition));
	}

	@Override
	public String countUnboundedRows(Table parent, String unbounded, long limit) {
		if (limit < 1) {
			throw new IllegalArgumentException("The limit must be 1 or more: " + limit);
		}
		return "SELECT COUNT(*) FROM (SELECT 1 FROM " + name(parent) + " PARTITION (" + quote(unbounded) + ") LIMIT "
				+ limit + ") rows_of_partition";
	}

	/**
	 * MySQL has no {@code DETACH PARTITION}. The rows of the partition are
	 * exchanged into a new empty table with the name of the partition, in the
	 * database of the table, and the empty partition is dropped:
	 * <ol>
	 * <li>{@code CREATE TABLE db.p LIKE db.t}</li>
	 * <li>{@code ALTER TABLE db.p REMOVE PARTITIONING}</li>
	 * <li>{@code LOCK TABLES db.t WRITE, db.p WRITE}: no other session writes to
	 * either until the partition is dropped</li>
	 * <li>{@code ALTER TABLE db.t EXCHANGE PARTITION p WITH TABLE db.p}</li>
	 * <li>{@code ALTER TABLE db.t DROP PARTITION p}</li>
	 * <li>{@code UNLOCK TABLES}</li>
	 * </ol>
	 * {@link DetachMode#FINALIZE} gives the same statements; the apply runs the
	 * ones that an interrupted run did not finish, checking the tables between them
	 * ({@code MySqlPartitionApplySupport#executeDetach}).
	 */
	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		if (mode == DetachMode.CONCURRENTLY) {
			throw new IllegalArgumentException("MySQL has no concurrent detach");
		}
		String table = name(parent);
		String detached = quote(parent.getSchemaName()) + "." + quote(partition.getName());
		return List.of(new SqlOperation("CREATE TABLE " + detached + " LIKE " + table, SqlType.CREATE),
				new SqlOperation("ALTER TABLE " + detached + " REMOVE PARTITIONING", SqlType.ALTER),
				new SqlOperation("LOCK TABLES " + table + " WRITE, " + detached + " WRITE", SqlType.LOCK),
				new SqlOperation("ALTER TABLE " + table + " EXCHANGE PARTITION " + quote(partition.getName())
						+ " WITH TABLE " + detached, SqlType.ALTER),
				new SqlOperation("ALTER TABLE " + table + " DROP PARTITION " + quote(partition.getName()),
						SqlType.DROP_PARTITION),
				new SqlOperation("UNLOCK TABLES", SqlType.LOCK));
	}

	/** {@code RENAME TABLE} to the archive database; the table id stays. */
	@Override
	public List<SqlOperation> archiveTable(Table table, String schemaName) {
		return List.of(new SqlOperation(
				"RENAME TABLE " + name(table) + " TO " + quote(schemaName) + "." + quote(table.getName()),
				SqlType.ALTER));
	}

	/**
	 * {@code DROP TABLE}. MySQL ignores {@code RESTRICT}; a table that another
	 * table refers to with a foreign key is not dropped, and the apply checks views
	 * before ({@code MySqlPartitionApplySupport#checkRetirePermissions}).
	 */
	@Override
	public List<SqlOperation> dropTable(Table table) {
		return List.of(new SqlOperation("DROP TABLE " + name(table), SqlType.DROP));
	}

	private static String definition(Table parent, String name, PartitionBound bound) {
		if (bound.type() != PartitionBound.Type.RANGE || bound.upper().size() != 1) {
			throw new IllegalArgumentException("A MySQL partition needs a RANGE bound on one key: " + bound);
		}
		PartitionBoundValue upper = bound.upper().get(0);
		if (upper.kind() != PartitionBoundValue.Kind.VALUE || upper.value() == null) {
			throw new IllegalArgumentException("The upper bound must be a typed value: " + bound);
		}
		MySqlPartitionKeys.Key key;
		try {
			key = MySqlPartitionKeys.recognize(parent);
		} catch (com.sqlapp.data.db.partition.PartitionKey.UnsupportedKeyException e) {
			throw new IllegalArgumentException(
					"The partition key of " + parent.getName() + " is not supported: " + e.getMessage(), e);
		}
		return "PARTITION " + quote(name) + " VALUES LESS THAN (" + key.toSql(upper.value()) + ")";
	}

	static String name(Table table) {
		return table.getSchemaName() == null ? quote(table.getName())
				: quote(table.getSchemaName()) + "." + quote(table.getName());
	}

	static String quote(String identifier) {
		return "`" + identifier.replace("`", "``") + "`";
	}
}
