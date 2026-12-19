/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005AlterPartitionFunctionFactory;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.PartitionOperation;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Constraint;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.PartitionFunction;
import com.sqlapp.data.schemas.PartitionScheme;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.TableSpace;
import com.sqlapp.util.CommonUtils;

/**
 * Partition maintenance SQL for SQL Server 2016 SP1 and later
 * ({@code RANGE RIGHT}). Reuses
 * {@link SqlServer2005AlterPartitionFunctionFactory} for {@code SPLIT RANGE}
 * and {@code MERGE RANGE}, and the dialect {@code CREATE TABLE} / index
 * factories for staging tables. See
 * {@code docs/development/partition-sqlserver.md}.
 */
public class SqlServerPartitionDdlFactory implements PartitionDdlFactory {

	/** Partitions of one table above which the plan warns. */
	public static final int MANY_PARTITIONS_WARNING = 1000;

	private static final DateTimeFormatter LOCAL_DATE_TIME = new DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd'T'HH:mm:ss").optionalStart()
			.appendFraction(ChronoField.NANO_OF_SECOND, 1, 7, true).optionalEnd().toFormatter();

	private final Dialect dialect;

	public SqlServerPartitionDdlFactory(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public Integer manyPartitionsWarning() {
		return MANY_PARTITIONS_WARNING;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS,
				PartitionOperation.DETACH, PartitionOperation.ARCHIVE_TABLE, PartitionOperation.DROP_TABLE);
	}

	@Override
	public boolean upperBoundsOnly() {
		return true;
	}

	@Override
	public boolean countsSplitRowsByBound() {
		return true;
	}

	@Override
	public boolean detachesLowestUnbounded() {
		return false;
	}

	@Override
	public boolean isCreateTransactional() {
		return true;
	}

	@Override
	public boolean requiresNoTransaction(DetachMode mode) {
		return false;
	}

	@Override
	public boolean finishesPendingDetaches() {
		return false;
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		return splitUnboundedPartition(parent, partition, bound, null, null);
	}

	@Override
	public List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded) {
		return splitUnboundedPartition(parent, partition, bound, unbounded, null);
	}

	@Override
	public List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded, String fileGroup) {
		PartitionScheme scheme = requireScheme(parent);
		PartitionFunction function = requireFunction(parent, scheme);
		String fg = !CommonUtils.isEmpty(fileGroup) ? fileGroup : lastFileGroup(scheme);
		if (CommonUtils.isEmpty(fg)) {
			throw new IllegalArgumentException(
					"Filegroup for NEXT USED could not be determined for partition scheme: " + scheme.getName());
		}
		if (bound == null || bound.type() != PartitionBound.Type.RANGE || bound.upper().size() != 1) {
			throw new IllegalArgumentException("A SQL Server RANGE bound needs one upper value: " + bound);
		}
		String literal = formatLiteral(bound.upper().get(0));
		List<SqlOperation> ops = new ArrayList<>();
		ops.add(new SqlOperation("ALTER PARTITION SCHEME " + quote(scheme.getName()) + " NEXT USED " + quote(fg),
				SqlType.ALTER, parent, partition));
		ops.addAll(alterPartitionFunction(function, literal, true, partition));
		return ops;
	}

	@Override
	public String countRows(Table table, PartitionKey key, List<PartitionBound> bounds, long limit) {
		if (bounds.isEmpty() || limit < 1) {
			throw new IllegalArgumentException("countRows needs bounds and a limit of 1 or more");
		}
		String qualifiedTable = qualified(table);
		String col = quote(key.columnName());
		StringBuilder sql = new StringBuilder("SELECT ");
		for (int i = 0; i < bounds.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			String upperLiteral = formatLiteral(bounds.get(i).upper().get(0));
			sql.append("(SELECT COUNT(*) FROM (SELECT TOP (").append(limit).append(") 1 AS x FROM ")
					.append(qualifiedTable).append(" WHERE ").append(col).append(" >= ").append(upperLiteral)
					.append(") s").append(i + 1).append(")");
		}
		return sql.toString();
	}

	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		if (mode != DetachMode.NORMAL) {
			throw new IllegalArgumentException(
					"SQL Server detach runs in one transaction; mode " + mode + " is not supported");
		}
		PartitionScheme scheme = requireScheme(parent);
		PartitionFunction function = requireFunction(parent, scheme);
		List<String> values = function.getValues();
		int partitionNumber = -1;
		String lowerRaw = null;
		for (int i = 1; i < values.size(); i++) {
			String lowerLiteral = SqlServerPartitionInspector.unquote(values.get(i - 1));
			String expectedName = SqlServerPartitionInspector.stagingName(parent.getName(), lowerLiteral);
			if (expectedName.equalsIgnoreCase(partition.getName())) {
				partitionNumber = i + 1;
				lowerRaw = values.get(i - 1);
				break;
			}
		}
		if (partitionNumber < 2 || lowerRaw == null) {
			throw new IllegalArgumentException("Partition " + partition.getName()
					+ " could not be matched to a detachable RANGE RIGHT partition of " + parent.getName());
		}
		String fg = fileGroupForPartition(scheme, partitionNumber);
		Table staging = buildStagingTable(parent, partition, fg);
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		List<SqlOperation> ops = new ArrayList<>();
		ops.addAll(registry.createSql(staging, SqlType.CREATE));
		ops.add(new SqlOperation("ALTER TABLE " + qualified(parent) + " SWITCH PARTITION " + partitionNumber + " TO "
				+ qualified(staging), SqlType.DETACH_PARTITION, parent, staging));
		ops.addAll(alterPartitionFunction(function, lowerRaw, false, staging));
		return ops;
	}

	@Override
	public List<SqlOperation> archiveTable(Table table, String schemaName) {
		return List.of(new SqlOperation("ALTER SCHEMA " + quote(schemaName) + " TRANSFER " + qualified(table),
				SqlType.ALTER, table));
	}

	@Override
	public List<SqlOperation> dropTable(Table table) {
		return List.of(new SqlOperation("DROP TABLE " + qualified(table), SqlType.DROP, table));
	}

	/**
	 * Reuses {@link SqlServer2005AlterPartitionFunctionFactory} for both
	 * {@code SPLIT RANGE} ({@code split == true}) and {@code MERGE RANGE}
	 * ({@code split == false}).
	 */
	private List<SqlOperation> alterPartitionFunction(PartitionFunction function, String valueLiteral, boolean split,
			Table targetTable) {
		PartitionFunction before = function.clone();
		PartitionFunction after = function.clone();
		if (split) {
			if (!after.getValues().contains(valueLiteral)) {
				after.getValues().add(valueLiteral);
			}
		} else {
			after.getValues().remove(valueLiteral);
		}
		var registry = dialect.createSqlFactoryRegistry();
		SqlServer2005AlterPartitionFunctionFactory factory = (SqlServer2005AlterPartitionFunctionFactory) registry
				.getSqlFactory(before, SqlType.ALTER);
		List<SqlOperation> generated = factory.createDiffSql(before.diff(after));
		SqlType type = split ? SqlType.ADD_PARTITION : SqlType.DROP_PARTITION;
		return generated.stream().map(op -> new SqlOperation(op.getSqlText(), type, before, targetTable)).toList();
	}

	private Table buildStagingTable(Table parent, Table partition, String fileGroup) {
		Table staging = parent.clone();
		staging.setName(partition.getName());
		staging.setSchemaName(partition.getSchemaName() != null ? partition.getSchemaName() : parent.getSchemaName());
		staging.setPartitioning(null);
		staging.setTableSpaceName(fileGroup);
		String prefix = staging.getName() + "_";
		int idx = 0;
		for (Constraint constraint : staging.getConstraints()) {
			if (!CommonUtils.isEmpty(constraint.getName())) {
				constraint.setName(truncateName(prefix + constraint.getName(), ++idx));
			}
		}
		for (Index index : staging.getIndexes()) {
			if (index.getPartitioning() != null) {
				index.getPartitioning().setPartitionSchemeName(null);
				index.getPartitioning().getPartitioningColumns().clear();
			}
			index.setTableSpaceName(fileGroup);
			if (!CommonUtils.isEmpty(index.getName())) {
				index.setName(truncateName(prefix + index.getName(), ++idx));
			}
		}
		return staging;
	}

	private static String truncateName(String name, int suffix) {
		if (name.length() <= SqlServerPartitionInspector.MAX_IDENTIFIER_CHARACTERS) {
			return name;
		}
		String tag = "_" + suffix;
		return name.substring(0, SqlServerPartitionInspector.MAX_IDENTIFIER_CHARACTERS - tag.length()) + tag;
	}

	private static PartitionScheme requireScheme(Table parent) {
		PartitionScheme scheme = SqlServerPartitionInspector.resolveScheme(parent);
		if (scheme == null) {
			throw new IllegalArgumentException("Partition scheme not found for table: " + parent.getName());
		}
		return scheme;
	}

	private static PartitionFunction requireFunction(Table parent, PartitionScheme scheme) {
		PartitionFunction function = SqlServerPartitionInspector.resolveFunction(parent, scheme);
		if (function == null) {
			throw new IllegalArgumentException(
					"Partition function not found for partition scheme: " + scheme.getName());
		}
		if (!function.isBoundaryValueOnRight()) {
			throw new IllegalArgumentException(
					"SQL Server RANGE LEFT partition functions are not supported: " + function.getName());
		}
		return function;
	}

	private static String lastFileGroup(PartitionScheme scheme) {
		List<TableSpace> spaces = scheme.getTableSpaces();
		if (spaces == null || spaces.isEmpty()) {
			return null;
		}
		return spaces.get(spaces.size() - 1).getName();
	}

	private static String fileGroupForPartition(PartitionScheme scheme, int partitionNumber) {
		List<TableSpace> spaces = scheme.getTableSpaces();
		if (spaces == null || spaces.isEmpty()) {
			return "PRIMARY";
		}
		int index = Math.min(partitionNumber - 1, spaces.size() - 1);
		return spaces.get(index).getName();
	}

	static String formatLiteral(PartitionBoundValue boundValue) {
		if (boundValue == null || boundValue.kind() != PartitionBoundValue.Kind.VALUE) {
			throw new IllegalArgumentException("Expected a typed boundary value: " + boundValue);
		}
		Object value = boundValue.value();
		if (value instanceof LocalDate date) {
			return "'" + date.format(DateTimeFormatter.ISO_LOCAL_DATE) + "'";
		}
		if (value instanceof LocalDateTime dt) {
			return "'" + dt.format(LOCAL_DATE_TIME) + "'";
		}
		if (value instanceof OffsetDateTime odt) {
			return "'" + odt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) + "'";
		}
		if (boundValue.literal() != null) {
			return "'" + boundValue.literal().replace("'", "''") + "'";
		}
		throw new IllegalArgumentException("Unsupported SQL Server boundary value: " + value);
	}

	static String qualified(Table table) {
		return CommonUtils.isEmpty(table.getSchemaName()) ? quote(table.getName())
				: quote(table.getSchemaName()) + "." + quote(table.getName());
	}

	static String quote(String identifier) {
		return "[" + identifier.replace("]", "]]") + "]";
	}
}
