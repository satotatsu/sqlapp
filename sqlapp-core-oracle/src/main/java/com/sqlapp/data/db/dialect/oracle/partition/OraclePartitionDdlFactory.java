/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.partition;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.PartitionOperation;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.Table;

/**
 * Partition maintenance DDL factory for Oracle 18c+ (12.2+ dialect model).
 * Reuses the dialect's {@code OracleAlterTableFactory} /
 * {@code OracleTablePartitionMaintenance} / {@code OracleLocalPartitionSplit}
 * for {@code ADD PARTITION}, {@code SPLIT PARTITION}, and
 * {@code DROP PARTITION}.
 * <p>
 * Oracle DDL auto-commits: creation and detach run outside transactions, and
 * detach uses {@code CREATE TABLE ... FOR EXCHANGE WITH TABLE},
 * {@code EXCHANGE PARTITION}, and {@code DROP PARTITION} with step-by-step
 * recovery ({@link DetachMode#FINALIZE}). Oracle has no cross-schema table
 * rename, so {@link PartitionOperation#ARCHIVE_TABLE} is not offered.
 * </p>
 */
public class OraclePartitionDdlFactory implements PartitionDdlFactory {

	/** Partitions of one table above which the plan warns. */
	public static final int MANY_PARTITIONS_WARNING = 1000;

	private final Dialect dialect;

	public OraclePartitionDdlFactory(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public Integer manyPartitionsWarning() {
		return MANY_PARTITIONS_WARNING;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS,
				PartitionOperation.DETACH, PartitionOperation.DROP_TABLE);
	}

	@Override
	public boolean upperBoundsOnly() {
		return true;
	}

	@Override
	public boolean detachesLowestUnbounded() {
		return true;
	}

	@Override
	public boolean isCreateTransactional() {
		return false;
	}

	@Override
	public boolean requiresNoTransaction(DetachMode mode) {
		return true;
	}

	@Override
	public boolean finishesPendingDetaches() {
		return true;
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		String sqlBound = boundSql(parent, bound);
		Table before = parent.clone();
		Table after = parent.clone();
		before.setDialect(dialect);
		after.setDialect(dialect);
		Partition added = new Partition(partition.getName()).setHighValue(sqlBound);
		after.getPartitioning().getPartitions().add(added);
		for (Index index : after.getIndexes()) {
			if (isLocal(index) && index.getPartitioning() != null) {
				Partition seg = new Partition(partition.getName()).setHighValue(sqlBound);
				seg.getSpecifics().put("oracle.index.status", "USABLE");
				index.getPartitioning().getPartitions().add(seg);
			}
		}
		List<SqlOperation> ops = alterTable(before, after, true, false);
		List<SqlOperation> result = new ArrayList<>(ops.size());
		for (SqlOperation op : ops) {
			SqlType type = op.getSqlText().contains("ADD PARTITION") ? SqlType.ADD_PARTITION : op.getSqlType();
			result.add(new SqlOperation(op.getSqlText(), type, partition));
		}
		return result;
	}

	@Override
	public List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded) {
		String sqlBound = boundSql(parent, bound);
		Table before = parent.clone();
		Table after = parent.clone();
		before.setDialect(dialect);
		after.setDialect(dialect);
		int pos = findPartitionIndex(after.getPartitioning().getPartitions(), unbounded);
		if (pos < 0) {
			throw new IllegalArgumentException(
					"Unbounded partition not found on " + parent.getName() + ": " + unbounded);
		}
		Partition source = after.getPartitioning().getPartitions().get(pos);
		Partition left = source.clone();
		left.setName(partition.getName());
		left.setHighValue(sqlBound);
		after.getPartitioning().getPartitions().add(pos, left);
		for (Index index : after.getIndexes()) {
			if (isLocal(index) && index.getPartitioning() != null
					&& pos < index.getPartitioning().getPartitions().size()) {
				Partition srcSeg = index.getPartitioning().getPartitions().get(pos);
				Partition leftSeg = srcSeg.clone();
				leftSeg.setName(partition.getName());
				leftSeg.setHighValue(sqlBound);
				leftSeg.getSpecifics().put("oracle.index.status", "USABLE");
				index.getPartitioning().getPartitions().add(pos, leftSeg);
			}
		}
		List<SqlOperation> ops = alterTable(before, after, true, false);
		List<SqlOperation> result = new ArrayList<>(ops.size());
		for (SqlOperation op : ops) {
			SqlType type = op.getSqlText().contains("SPLIT PARTITION") ? SqlType.ADD_PARTITION : op.getSqlType();
			result.add(new SqlOperation(op.getSqlText(), type, partition));
		}
		return result;
	}

	@Override
	public String countUnboundedRows(Table parent, String unbounded, long limit) {
		if (limit < 1) {
			throw new IllegalArgumentException("The limit must be 1 or more: " + limit);
		}
		OracleSqlBuilder builder = builder();
		builder._add("SELECT COUNT(*) FROM (SELECT 1 FROM ").name(parent, true)._add(" PARTITION (")
				._add(dialect.quote(unbounded))._add(") WHERE ROWNUM <= ")._add(limit)._add(")");
		return builder.toString();
	}

	/**
	 * Detaches a partition in three auto-committing steps:
	 * <ol>
	 * <li>{@code CREATE TABLE schema.p FOR EXCHANGE WITH TABLE schema.parent}</li>
	 * <li>{@code ALTER TABLE schema.parent EXCHANGE PARTITION p WITH TABLE schema.p WITH VALIDATION UPDATE [GLOBAL] INDEXES}</li>
	 * <li>{@code ALTER TABLE schema.parent DROP PARTITION p UPDATE [GLOBAL] INDEXES}
	 * (via {@code OracleAlterTableFactory})</li>
	 * </ol>
	 * {@link DetachMode#FINALIZE} returns the same statements;
	 * {@link OraclePartitionApplySupport#executeDetach} checks live state between
	 * steps to finish an interrupted detach.
	 */
	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		if (mode == DetachMode.CONCURRENTLY) {
			throw new IllegalArgumentException("Oracle has no concurrent detach");
		}
		Table detached = new Table(partition.getName());
		detached.setSchemaName(parent.getSchemaName());
		boolean iot = "INDEX".equals(parent.getSpecifics().get("oracle.table.organization"));

		OracleSqlBuilder create = builder();
		create.create().table().space().name(detached, true)._add(" FOR EXCHANGE WITH TABLE ").name(parent, true);

		OracleSqlBuilder exchange = builder();
		exchange.alter().table().space().name(parent, true)._add(" EXCHANGE PARTITION ").name(partition.getName())
				._add(" WITH TABLE ").name(detached, true)._add(" WITH VALIDATION ")
				._add(iot ? "UPDATE GLOBAL INDEXES" : "UPDATE INDEXES");

		List<SqlOperation> result = new ArrayList<>();
		result.add(new SqlOperation(create.toString(), SqlType.CREATE, detached));
		result.add(new SqlOperation(exchange.toString(), SqlType.DETACH_PARTITION, parent, detached));

		// Reuse OracleAlterTableFactory / OracleTablePartitionMaintenance for DROP
		// PARTITION
		Table before = parent.clone();
		Table after = parent.clone();
		before.setDialect(dialect);
		after.setDialect(dialect);
		int pos = findPartitionIndex(after.getPartitioning().getPartitions(), partition.getName());
		if (pos >= 0 && after.getPartitioning().getPartitions().size() > 1) {
			after.getPartitioning().getPartitions().remove(pos);
			for (Index index : after.getIndexes()) {
				if (isLocal(index) && index.getPartitioning() != null
						&& pos < index.getPartitioning().getPartitions().size()) {
					index.getPartitioning().getPartitions().remove(pos);
				}
			}
			for (SqlOperation op : alterTable(before, after, false, true)) {
				SqlType type = op.getSqlText().contains("DROP PARTITION") ? SqlType.DROP_PARTITION : op.getSqlType();
				result.add(new SqlOperation(op.getSqlText(), type, parent, detached));
			}
		} else {
			OracleSqlBuilder drop = builder();
			drop.alter().table().space().name(parent, true)._add(" DROP PARTITION ").name(partition.getName())
					._add(iot ? " UPDATE GLOBAL INDEXES" : " UPDATE INDEXES");
			result.add(new SqlOperation(drop.toString(), SqlType.DROP_PARTITION, parent, detached));
		}
		return result;
	}

	@Override
	public List<SqlOperation> dropTable(Table table) {
		OracleSqlBuilder builder = builder();
		builder.drop().table().space().name(table, true)._add(" PURGE");
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP, table));
	}

	private List<SqlOperation> alterTable(Table before, Table after, boolean allowAdd, boolean allowDrop) {
		SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		registry.getTableOptions().setAllowAddPartition(allowAdd);
		registry.getTableOptions().setAllowDropPartition(allowDrop);
		return registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler().setComparePartitions(true)));
	}

	private String boundSql(Table parent, PartitionBound bound) {
		if (bound == null || bound.type() != PartitionBound.Type.RANGE || bound.upper().size() != 1) {
			throw new IllegalArgumentException("An Oracle partition needs a RANGE bound on one key: " + bound);
		}
		PartitionBoundValue upper = bound.upper().get(0);
		if (upper.kind() != PartitionBoundValue.Kind.VALUE || upper.value() == null) {
			throw new IllegalArgumentException("The upper bound must be a typed value: " + bound);
		}
		OraclePartitionKeys.Key key;
		try {
			key = OraclePartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			throw new IllegalArgumentException(
					"The partition key of " + parent.getName() + " is not supported: " + e.getMessage(), e);
		}
		return key.toSql(upper.value());
	}

	private OracleSqlBuilder builder() {
		return (OracleSqlBuilder) dialect.createSqlBuilder();
	}

	private static boolean isLocal(Index index) {
		return "LOCAL".equalsIgnoreCase(index.getSpecifics().get("oracle.index.locality"));
	}

	private static int findPartitionIndex(List<Partition> partitions, String name) {
		for (int i = 0; i < partitions.size(); i++) {
			if (name != null && name.equalsIgnoreCase(partitions.get(i).getName())) {
				return i;
			}
		}
		return -1;
	}
}
