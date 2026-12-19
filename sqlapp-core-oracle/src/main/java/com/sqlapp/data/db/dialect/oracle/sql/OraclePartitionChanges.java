/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.sql;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.oracle.Oracle10g;
import com.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnCollection;
import com.sqlapp.data.schemas.DbObject;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.EqualsHandler;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.PartitionParent;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * Partition membership changes of an Oracle schema difference. Partitions take
 * part only when they are compared (see
 * {@link DefaultSchemaEqualsHandler#setComparePartitions(boolean)}).
 * <ul>
 * <li>A table that becomes a partition ({@link Kind#ATTACH}) is mapped to
 * {@code ALTER TABLE parent EXCHANGE PARTITION partition_name WITH TABLE table WITH VALIDATION UPDATE [GLOBAL] INDEXES}
 * ({@link SqlType#ATTACH_PARTITION}), placed after other table changes (so any
 * {@code ADD PARTITION} or column changes run first).</li>
 * <li>A partition that becomes a standalone table ({@link Kind#DETACH}) is
 * mapped to
 * {@code ALTER TABLE parent EXCHANGE PARTITION partition_name WITH TABLE table WITH VALIDATION UPDATE [GLOBAL] INDEXES}
 * ({@link SqlType#DETACH_PARTITION}), placed before other table changes (so any
 * {@code DROP PARTITION} runs after the rows are exchanged out).</li>
 * <li>A partition whose parent or bound changed ({@link Kind#OTHER}) stops SQL
 * generation with an {@link IllegalArgumentException}, or writes a
 * {@link SqlType#COMMENT} warning when
 * {@link DefaultSchemaEqualsHandler#setSkipPartitionChanges(boolean)} is
 * enabled.</li>
 * </ul>
 */
public final class OraclePartitionChanges {

	private OraclePartitionChanges() {
	}

	/** What is generated for a partition membership change. */
	public enum Kind {
		/** A standalone table becomes a partition via {@code EXCHANGE PARTITION}. */
		ATTACH,
		/** A partition becomes a standalone table via {@code EXCHANGE PARTITION}. */
		DETACH,
		/** No SQL: a changed bound or parent. */
		OTHER
	}

	/**
	 * A partition membership change detected between two tables.
	 *
	 * @param table       table name, with its schema when present
	 * @param parent      parent table before and after
	 * @param before      bound before
	 * @param after       bound after
	 * @param kind        what is generated for the change
	 * @param original    table before
	 * @param target      table after
	 * @param parentTable resolved parent table from the schema when present, or
	 *                    {@code null}
	 */
	public record Change(String table, String parent, String before, String after, Kind kind, Table original,
			Table target, Table parentTable) {

		@Override
		public String toString() {
			return "partition " + table + " of " + parent + ": " + before + " -> " + after;
		}
	}

	/**
	 * SQL for the partition membership changes of a difference.
	 *
	 * @param first   warnings and detaches, to run before the other changes
	 * @param last    attaches, to run after the other changes
	 * @param handled {@code true} when a change was generated or skipped, so that
	 *                original {@link PartitionParent} values are kept before
	 *                generating the remaining SQL
	 */
	public record Resolution(List<SqlOperation> first, List<SqlOperation> last, boolean handled) {
	}

	/**
	 * Resolves partition membership changes into Oracle {@code EXCHANGE PARTITION}
	 * operations, and stops at or warns about changed bounds/parents.
	 *
	 * @param difference         the difference SQL is generated for
	 * @param changes            changes found for it
	 * @param dialect            dialect of the SQL
	 * @param decorateSchemaName {@code true} to write schema names
	 * @return operations to prepend/append
	 * @throws IllegalArgumentException when unsupported changes exist and are not
	 *                                  skipped, or when the dialect is older than
	 *                                  Oracle 10g
	 */
	public static Resolution resolve(DbObjectDifference difference, List<Change> changes, Dialect dialect,
			boolean decorateSchemaName) {
		if (!DefaultSchemaEqualsHandler.isComparePartitions(difference) || changes.isEmpty()) {
			return new Resolution(List.of(), List.of(), false);
		}
		List<Change> generated = changes.stream().filter(change -> change.kind() != Kind.OTHER).toList();
		List<Change> others = changes.stream().filter(change -> change.kind() == Kind.OTHER).toList();
		List<SqlOperation> first = checkOthers(difference, others);
		List<SqlOperation> last = new ArrayList<>();
		for (Change change : generated) {
			if (!(dialect instanceof Oracle10g)) {
				throw new IllegalArgumentException(
						"Oracle EXCHANGE PARTITION requires Oracle 10g or later: " + change.table());
			}
			Table member = change.kind() == Kind.DETACH ? change.original() : change.target();
			validateExchangePreconditions(change, member);
			Table parent = parentTable(member);
			boolean parentIot = change.parentTable() != null
					&& OracleTablePartitionMaintenance.iot(change.parentTable());
			boolean qualifyParent = decorateSchemaName
					|| !CommonUtils.eq(parent.getSchemaName(), member.getSchemaName());
			OracleSqlBuilder builder = (OracleSqlBuilder) dialect.createSqlBuilder();
			builder.alter().table().space().name(parent, qualifyParent).space()._add("EXCHANGE PARTITION ")
					.name(member.getName())._add(" WITH TABLE ").name(member, decorateSchemaName)
					._add(" WITH VALIDATION ")._add(parentIot ? "UPDATE GLOBAL INDEXES" : "UPDATE INDEXES");
			SqlType sqlType = change.kind() == Kind.DETACH ? SqlType.DETACH_PARTITION : SqlType.ATTACH_PARTITION;
			SqlOperation operation = new SqlOperation(builder.toString(), sqlType, change.original(), change.target());
			if (change.kind() == Kind.DETACH) {
				first.add(operation);
			} else {
				last.add(operation);
				appendLocalIndexRebuilds(change, member, dialect, decorateSchemaName, last);
			}
		}
		return new Resolution(first, last, !first.isEmpty() || !last.isEmpty());
	}

	private static List<SqlOperation> checkOthers(DbObjectDifference difference, List<Change> others) {
		if (others.isEmpty()) {
			return new ArrayList<>();
		}
		if (!DefaultSchemaEqualsHandler.isSkipPartitionChanges(difference)) {
			StringBuilder builder = new StringBuilder(
					"Oracle partition membership changes cannot be generated as SQL: only a table that becomes or stops"
							+ " being a partition is mapped to EXCHANGE PARTITION, not a changed bound or parent."
							+ " Change them by hand, or set skipPartitionChanges of the equals handler to leave them out"
							+ " with a warning:");
			for (Change change : others) {
				builder.append("\n  ").append(change);
			}
			throw new IllegalArgumentException(builder.toString());
		}
		List<SqlOperation> warnings = new ArrayList<>(others.size());
		for (Change change : others) {
			warnings.add(new SqlOperation("-- WARNING: not applied, " + change.toString().replace('\n', ' '),
					SqlType.COMMENT, change.original(), change.target()));
		}
		return warnings;
	}

	/** Finds partition membership changes between the tables of two catalogs. */
	public static List<Change> find(Catalog original, Catalog target) {
		if (original == null || target == null) {
			return List.of();
		}
		return find(tables(original.getSchemas()), tables(target.getSchemas()));
	}

	/** Finds partition membership changes between the tables of two schemas. */
	public static List<Change> find(Schema original, Schema target) {
		if (original == null || target == null) {
			return List.of();
		}
		return find(original.getTables(), target.getTables());
	}

	/** Finds partition membership changes between matching tables. */
	public static List<Change> find(Collection<Table> originals, Collection<Table> targets) {
		Map<String, Table> originalMap = map(originals);
		Map<String, Table> targetMap = map(targets);
		List<Change> changes = new ArrayList<>();
		for (Map.Entry<String, Table> entry : originalMap.entrySet()) {
			Table target = targetMap.get(entry.getKey());
			if (target != null) {
				addChange(entry.getValue(), originalMap, target, targetMap, changes);
			}
		}
		return changes;
	}

	/** Finds partition membership changes of one table. */
	public static List<Change> find(Table original, Table target) {
		if (original == null || target == null) {
			return List.of();
		}
		List<Change> changes = new ArrayList<>();
		addChange(original, map(siblings(original)), target, map(siblings(target)), changes);
		return changes;
	}

	/**
	 * Copies the original {@link PartitionParent} onto each matching target table
	 * so that handled changes are not processed again by downstream factories.
	 */
	public static void keepOriginal(Collection<Table> originals, Collection<Table> targets) {
		Map<String, Table> originalMap = map(originals);
		for (Table target : targets) {
			Table original = originalMap.get(key(target));
			if (original == null) {
				continue;
			}
			target.setPartitionParent(
					original.getPartitionParent() == null ? null : original.getPartitionParent().clone());
		}
	}

	/** @see #keepOriginal(Collection, Collection) */
	public static void keepOriginal(Catalog original, Catalog target) {
		keepOriginal(tables(original.getSchemas()), tables(target.getSchemas()));
	}

	/** @see #keepOriginal(Collection, Collection) */
	public static void keepOriginal(Schema original, Schema target) {
		keepOriginal(original.getTables(), target.getTables());
	}

	/**
	 * Re-diffs two objects using the same equals handler as the original
	 * difference.
	 */
	static <T extends DbObject<T>> DbObjectDifference diff(T original, T target,
			DbObjectDifference originalDifference) {
		EqualsHandler handler = originalDifference.getUsedEqualsHandler();
		return handler == null ? original.diff(target) : original.diff(target, handler);
	}

	private static Table parentTable(Table partition) {
		PartitionParent partitionParent = partition.getPartitionParent();
		Table parent = new Table(partitionParent.getTableName());
		parent.setSchemaName(
				partitionParent.getSchemaName() != null ? partitionParent.getSchemaName() : partition.getSchemaName());
		return parent;
	}

	private static Collection<Table> siblings(Table table) {
		if (table.getParent() instanceof Collection<?> collection) {
			List<Table> tables = new ArrayList<>();
			for (Object value : collection) {
				if (value instanceof Table sibling) {
					tables.add(sibling);
				}
			}
			if (tables.stream().anyMatch(sibling -> sibling == table)) {
				return tables;
			}
		}
		return List.of(table);
	}

	private static List<Table> tables(Collection<Schema> schemas) {
		List<Table> tables = new ArrayList<>();
		for (Schema schema : schemas) {
			tables.addAll(schema.getTables());
		}
		return tables;
	}

	private static void addChange(Table original, Map<String, Table> originals, Table target,
			Map<String, Table> targets, List<Change> changes) {
		boolean originalPartition = isPartition(original);
		boolean targetPartition = isPartition(target);
		if (!originalPartition && !targetPartition) {
			return;
		}
		String originalParent = originalPartition ? parentName(original) : null;
		String targetParent = targetPartition ? parentName(target) : null;
		String originalBound = originalPartition ? boundText(original) : "(not a partition)";
		String targetBound = targetPartition ? boundText(target) : "(not a partition)";
		if (originalPartition && targetPartition && CommonUtils.eq(originalParent, targetParent)
				&& normalize(originalBound).equals(normalize(targetBound))) {
			return;
		}
		Kind kind;
		if (!originalPartition) {
			kind = Kind.ATTACH;
		} else if (!targetPartition) {
			kind = Kind.DETACH;
		} else {
			kind = Kind.OTHER;
		}
		Table parentObj = null;
		if (kind == Kind.DETACH) {
			parentObj = resolveParent(original, originals);
		} else if (kind == Kind.ATTACH) {
			parentObj = resolveParent(target, targets);
			if (parentObj == null) {
				parentObj = resolveParent(target, originals);
			}
		}
		String parentSummary = originalPartition && targetPartition && CommonUtils.eq(originalParent, targetParent)
				? originalParent
				: (originalParent == null ? "(none)" : originalParent) + " -> "
						+ (targetParent == null ? "(none)" : targetParent);
		changes.add(new Change(qualified(target), parentSummary, originalBound, targetBound, kind, original, target,
				parentObj));
	}

	private static void appendLocalIndexRebuilds(Change change, Table member, Dialect dialect,
			boolean decorateSchemaName, List<SqlOperation> operations) {
		Table parent = change.parentTable();
		if (parent == null || parent.getIndexes().isEmpty()) {
			return;
		}
		int partPos = partitionPosition(parent, member.getName());
		for (Index index : parent.getIndexes()) {
			if (!"LOCAL".equalsIgnoreCase(index.getSpecifics().get("oracle.index.locality"))) {
				continue;
			}
			String segmentName = member.getName();
			if (partPos >= 0 && index.getPartitioning() != null
					&& partPos < index.getPartitioning().getPartitions().size()) {
				String candidate = index.getPartitioning().getPartitions().get(partPos).getName();
				if (!CommonUtils.isEmpty(candidate)) {
					segmentName = candidate;
				}
			}
			OracleSqlBuilder rebuild = (OracleSqlBuilder) dialect.createSqlBuilder();
			rebuild.alter().index().space().name(index, decorateSchemaName)._add(" REBUILD PARTITION ")
					.name(segmentName);
			operations.add(new SqlOperation(rebuild.toString(), SqlType.REBUILD, index, index));
		}
	}

	private static int partitionPosition(Table parent, String partitionName) {
		if (parent.getPartitioning() == null || partitionName == null) {
			return -1;
		}
		var partitions = parent.getPartitioning().getPartitions();
		for (int i = 0; i < partitions.size(); i++) {
			if (partitionName.equalsIgnoreCase(partitions.get(i).getName())) {
				return i;
			}
		}
		return -1;
	}

	private static void validateExchangePreconditions(Change change, Table member) {
		if (member.getPartitioning() != null) {
			throw new IllegalArgumentException(
					"Oracle EXCHANGE PARTITION requires a non-partitioned standalone table: " + change.table());
		}
		Table parent = change.parentTable();
		if (parent == null) {
			return;
		}
		if (parent.getPartitioning() == null) {
			throw new IllegalArgumentException(
					"Oracle EXCHANGE PARTITION requires a partitioned parent table: " + qualified(parent));
		}
		if (!parent.getPartitioning().getPartitions().isEmpty()) {
			boolean exists = false;
			for (Partition part : parent.getPartitioning().getPartitions()) {
				if (part.getName() != null && part.getName().equalsIgnoreCase(member.getName())) {
					exists = true;
					break;
				}
			}
			if (!exists) {
				throw new IllegalArgumentException("Oracle EXCHANGE PARTITION requires partition " + member.getName()
						+ " to exist on parent table " + qualified(parent));
			}
		}
		ColumnCollection parentCols = parent.getColumns();
		ColumnCollection memberCols = member.getColumns();
		if (!parentCols.isEmpty() && !memberCols.isEmpty()) {
			if (parentCols.size() != memberCols.size()) {
				throw new IllegalArgumentException(
						"Oracle EXCHANGE PARTITION column count mismatch between parent " + qualified(parent) + " ("
								+ parentCols.size() + ") and table " + change.table() + " (" + memberCols.size() + ")");
			}
			for (int i = 0; i < parentCols.size(); i++) {
				Column left = parentCols.get(i);
				Column right = memberCols.get(i);
				if (!sameColumnLayout(left, right)) {
					throw new IllegalArgumentException("Oracle EXCHANGE PARTITION column mismatch at position "
							+ (i + 1) + " between parent " + qualified(parent) + "." + left.getName() + " and table "
							+ change.table() + "." + right.getName());
				}
			}
		}
	}

	private static boolean sameColumnLayout(Column left, Column right) {
		if (left.isNotNull() != right.isNotNull()) {
			return false;
		}
		if (left.getDataType() != null && right.getDataType() != null) {
			if (left.getDataType() != right.getDataType()) {
				return false;
			}
		} else if (!CommonUtils.eqIgnoreCase(left.getDataTypeName(), right.getDataTypeName())) {
			return false;
		}
		if (!CommonUtils.eq(left.getLength(), right.getLength())) {
			return false;
		}
		return CommonUtils.eq(left.getScale(), right.getScale());
	}

	private static Table resolveParent(Table partition, Map<String, Table> tables) {
		PartitionParent parent = partition.getPartitionParent();
		if (parent == null || CommonUtils.isEmpty(parent.getTableName())) {
			return null;
		}
		String schemaName = parent.getSchemaName() != null ? parent.getSchemaName() : partition.getSchemaName();
		return tables.get(schemaName + '\0' + parent.getTableName());
	}

	private static boolean isPartition(Table table) {
		PartitionParent parent = table.getPartitionParent();
		return parent != null && !CommonUtils.isEmpty(parent.getTableName());
	}

	private static String parentName(Table table) {
		PartitionParent parent = table.getPartitionParent();
		return qualified(parent.getSchemaName(), parent.getTableName());
	}

	private static String boundText(Table table) {
		PartitionParent parent = table.getPartitionParent();
		if (parent == null) {
			return "(no bound)";
		}
		if (!CommonUtils.isEmpty(parent.getLowValue()) && !CommonUtils.isEmpty(parent.getHighValue())) {
			return "FROM (" + parent.getLowValue() + ") TO (" + parent.getHighValue() + ")";
		}
		if (!CommonUtils.isEmpty(parent.getHighValue())) {
			return "VALUES LESS THAN (" + parent.getHighValue() + ")";
		}
		return "(no bound)";
	}

	private static String qualified(Table table) {
		return qualified(table.getSchemaName(), table.getName());
	}

	private static String qualified(String schemaName, String name) {
		return schemaName == null ? name : schemaName + "." + name;
	}

	private static String key(Table table) {
		return table.getSchemaName() + '\0' + table.getName();
	}

	private static Map<String, Table> map(Collection<Table> tables) {
		Map<String, Table> map = new LinkedHashMap<>();
		for (Table table : tables) {
			map.put(key(table), table);
		}
		return map;
	}

	private static String normalize(String text) {
		StringBuilder builder = new StringBuilder(text.length());
		char quote = 0;
		boolean pendingSpace = false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (quote != 0) {
				builder.append(c);
				if (c == quote) {
					quote = 0;
				}
				continue;
			}
			if (Character.isWhitespace(c)) {
				pendingSpace = true;
				continue;
			}
			if (pendingSpace && builder.length() > 0 && isWordChar(builder.charAt(builder.length() - 1))
					&& isWordChar(c)) {
				builder.append(' ');
			}
			pendingSpace = false;
			if (c == '\'' || c == '"') {
				quote = c;
				builder.append(c);
			} else {
				builder.append(Character.toLowerCase(c));
			}
		}
		return builder.toString();
	}

	private static boolean isWordChar(char c) {
		return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '\'' || c == '"';
	}
}
