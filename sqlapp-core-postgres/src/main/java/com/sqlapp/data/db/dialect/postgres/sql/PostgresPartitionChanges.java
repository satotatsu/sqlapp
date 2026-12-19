/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.sql;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.Postgres100;
import com.sqlapp.data.db.dialect.postgres.Postgres110;
import com.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionBoundParser;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionDdlFactory;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionKeyParser;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionKeyTypes;
import com.sqlapp.data.db.partition.StrictPartitionValueParser;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.PartitionParent;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * Partition changes of a schema difference. Partitions take part only when they
 * are compared (see
 * {@link DefaultSchemaEqualsHandler#setComparePartitions(boolean)}).
 * <ul>
 * <li>A table that becomes a partition is attached
 * ({@code ALTER TABLE parent ATTACH PARTITION table FOR VALUES ...}, with the
 * bound of the model), after the other changes; one that stops being a
 * partition is detached ({@code ALTER TABLE parent DETACH PARTITION table}),
 * before them. See {@link #resolve}.</li>
 * <li>No SQL is generated for a partition whose bound or parent changed, nor
 * for a partitioned table whose partition key changed: DETACH and ATTACH with a
 * new bound would check every row and lock the default partition, so by default
 * the SQL generation stops with an {@link IllegalArgumentException} that lists
 * every change. With
 * {@link DefaultSchemaEqualsHandler#setSkipPartitionChanges(boolean)} the
 * changes are left out and a warning ({@link SqlType#COMMENT}) is written for
 * each.</li>
 * </ul>
 * <p>
 * Bounds are compared by meaning: they are parsed with
 * {@link PostgresPartitionBoundParser}, and the values are read with the types
 * of the partition key columns, so that {@code '2024-01-01 00:00:00+09'} and
 * {@code '2023-12-31 15:00:00+00'} are the same bound. A bound that cannot be
 * read that way (an expression key, a bound that cannot be parsed or a key type
 * that is not known) is compared as normalized text, so an unreadable bound is
 * never taken as unchanged.
 * </p>
 */
public final class PostgresPartitionChanges {

	private PostgresPartitionChanges() {
	}

	/**
	 * A change that no SQL is generated for.
	 *
	 * @param table    partition or partitioned table, with its schema
	 * @param parent   parent table before and after, with its schema, or
	 *                 {@code null} for a partition key change
	 * @param before   bound or partition key before
	 * @param after    bound or partition key after
	 * @param kind     what is generated for the change
	 * @param original table before, for an {@link Kind#ATTACH} or
	 *                 {@link Kind#DETACH}
	 * @param target   table after, for an {@link Kind#ATTACH} or
	 *                 {@link Kind#DETACH}
	 */
	public record Change(String table, String parent, String before, String after, Kind kind, Table original,
			Table target) {

		/**
		 * A change that no SQL is generated for.
		 */
		public Change(String table, String parent, String before, String after) {
			this(table, parent, before, after, Kind.OTHER, null, null);
		}

		@Override
		public String toString() {
			return (parent == null ? "partitioned table " + table : "partition " + table + " of " + parent) + ": "
					+ before + " -> " + after;
		}
	}

	/** What is generated for a change. */
	public enum Kind {
		/** A table becomes a partition: {@code ATTACH PARTITION}. */
		ATTACH,
		/** A partition becomes a table: {@code DETACH PARTITION}. */
		DETACH,
		/** No SQL: a changed bound or parent, or a changed partition key. */
		OTHER
	}

	/**
	 * SQL for the partition changes of a difference.
	 *
	 * @param first   warnings and detaches, to run before the other changes
	 * @param last    attaches, to run after the other changes
	 * @param handled {@code true} when a change was generated or skipped, so that
	 *                the partition definitions of the original tables are to be
	 *                kept ({@link #keepOriginal}) before the other changes are
	 *                generated
	 */
	public record Resolution(List<SqlOperation> first, List<SqlOperation> last, boolean handled) {
	}

	/**
	 * Generates the attaches and detaches of a difference, and stops at, or warns
	 * about, the other changes as {@link #check} does.
	 *
	 * @param difference         the difference SQL is generated for
	 * @param changes            changes found for it
	 * @param dialect            dialect of the SQL
	 * @param decorateSchemaName {@code true} to write the schema names
	 * @throws IllegalArgumentException when there are other changes and they are
	 *                                  not skipped
	 */
	public static Resolution resolve(DbObjectDifference difference, List<Change> changes, Dialect dialect,
			boolean decorateSchemaName) {
		changes = compared(difference, changes);
		List<Change> generated = changes.stream().filter(change -> change.kind() != Kind.OTHER).toList();
		List<Change> others = changes.stream().filter(change -> change.kind() == Kind.OTHER).toList();
		List<SqlOperation> first = check(difference, others);
		List<SqlOperation> last = new ArrayList<>();
		for (Change change : generated) {
			if (!(dialect instanceof Postgres100)) {
				throw new IllegalArgumentException(
						"Declarative partition ATTACH/DETACH requires PostgreSQL 10 or later: " + change.table());
			}
			PostgresSqlBuilder builder = (PostgresSqlBuilder) dialect.createSqlBuilder();
			if (change.kind() == Kind.DETACH) {
				Table parent = parentTable(change.original());
				PostgresPartitionDdlFactory.appendDetach(builder, parent, change.original(),
						PartitionDdlFactory.DetachMode.NORMAL, decorateSchemaName);
				first.add(new SqlOperation(builder.toString(), SqlType.DETACH_PARTITION, change.original(),
						change.target()));
			} else {
				String bound = boundExpression(change.target());
				PartitionBound parsed = PostgresPartitionBoundParser.parse(bound);
				if (parsed != null
						&& (parsed.type() == PartitionBound.Type.DEFAULT || parsed.type() == PartitionBound.Type.HASH)
						&& !(dialect instanceof Postgres110)) {
					throw new IllegalArgumentException(
							parsed.type() + " partitions require PostgreSQL 11 or later: " + change.table());
				}
				Table parent = parentTable(change.target());
				builder._add("ALTER TABLE ").name(parent, decorateSchemaName)._add(" ATTACH PARTITION ")
						.name(change.target(), decorateSchemaName).space()._add(bound);
				last.add(new SqlOperation(builder.toString(), SqlType.ATTACH_PARTITION, change.original(),
						change.target()));
			}
		}
		return new Resolution(first, last, !first.isEmpty() || !last.isEmpty());
	}

	private static Table parentTable(Table partition) {
		PartitionParent partitionParent = partition.getPartitionParent();
		Table parent = new Table(partitionParent.getTableName());
		parent.setSchemaName(
				partitionParent.getSchemaName() != null ? partitionParent.getSchemaName() : partition.getSchemaName());
		return parent;
	}

	private static List<Change> compared(DbObjectDifference difference, List<Change> changes) {
		if (!DefaultSchemaEqualsHandler.isComparePartitions(difference)) {
			// partitions are left out of the comparison; a partition key change stays
			return changes.stream().filter(change -> change.parent() == null).toList();
		}
		return changes;
	}

	/**
	 * Finds the changes between the tables of two catalogs.
	 */
	public static List<Change> find(Catalog original, Catalog target) {
		return find(tables(original.getSchemas()), tables(target.getSchemas()));
	}

	/**
	 * Finds the changes between the tables of two schemas.
	 */
	public static List<Change> find(Schema original, Schema target) {
		return find(original.getTables(), target.getTables());
	}

	private static List<Table> tables(Collection<Schema> schemas) {
		List<Table> tables = new ArrayList<>();
		for (Schema schema : schemas) {
			tables.addAll(schema.getTables());
		}
		return tables;
	}

	/**
	 * Finds the changes between tables of the same schema and name. Tables only on
	 * one side are added or dropped, which is not a change here.
	 *
	 * @param originals tables before
	 * @param targets   tables after
	 * @return the changes, in the order of the original tables
	 */
	public static List<Change> find(Collection<Table> originals, Collection<Table> targets) {
		Map<String, Table> originalMap = map(originals);
		Map<String, Table> targetMap = map(targets);
		List<Change> changes = new ArrayList<>();
		for (Map.Entry<String, Table> entry : originalMap.entrySet()) {
			Table target = targetMap.get(entry.getKey());
			if (target != null) {
				addChanges(entry.getValue(), originalMap, target, targetMap, changes);
			}
		}
		return changes;
	}

	/**
	 * Finds the changes of one table. The other tables of its schema, when it has
	 * one, give the types of the partition key of its parent.
	 *
	 * @param original table before
	 * @param target   table after
	 * @return the changes of the table
	 */
	public static List<Change> find(Table original, Table target) {
		List<Change> changes = new ArrayList<>();
		if (original != null && target != null) {
			addChanges(original, map(siblings(original)), target, map(siblings(target)), changes);
		}
		return changes;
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

	/**
	 * Stops with the changes, or, when the difference was computed with
	 * {@link DefaultSchemaEqualsHandler#isSkipPartitionChanges()}, returns a
	 * warning for each of them.
	 *
	 * @param difference the difference SQL is generated for
	 * @param changes    changes found for it
	 * @return warnings, empty when there are no changes
	 * @throws IllegalArgumentException when there are changes and they are not
	 *                                  skipped
	 */
	public static List<SqlOperation> check(DbObjectDifference difference, List<Change> changes) {
		changes = compared(difference, changes);
		if (changes.isEmpty()) {
			return new ArrayList<>();
		}
		if (!DefaultSchemaEqualsHandler.isSkipPartitionChanges(difference)) {
			StringBuilder builder = new StringBuilder(
					"PostgreSQL partition changes cannot be generated as SQL: only a table that becomes or stops being"
							+ " a partition is attached or detached, not a changed bound, parent or partition key."
							+ " Change them by hand, or set skipPartitionChanges of the equals handler to leave them out"
							+ " with a warning:");
			for (Change change : changes) {
				builder.append("\n  ").append(change);
			}
			throw new IllegalArgumentException(builder.toString());
		}
		List<SqlOperation> warnings = new ArrayList<>();
		for (Change change : changes) {
			warnings.add(new SqlOperation("-- WARNING: not applied, " + change.toString().replace('\n', ' '),
					SqlType.COMMENT, difference.getOriginal(), difference.getTarget()));
		}
		return warnings;
	}

	/**
	 * Puts the partition definition of each original table on the target table of
	 * the same name, so that skipped changes are not seen again by the factories
	 * that run after the check.
	 */
	public static void keepOriginal(Collection<Table> originals, Collection<Table> targets) {
		Map<String, Table> originalMap = map(originals);
		for (Table target : targets) {
			Table original = originalMap.get(key(target));
			if (original == null) {
				continue;
			}
			keepInherited(original, target);
			target.setPartitionParent(
					original.getPartitionParent() == null ? null : original.getPartitionParent().clone());
			copySpecific(original, target, Postgres100TableReader.PARTITION_BOUND_SPECIFIC);
			copySpecific(original, target, PARTITION_BY_SPECIFIC);
			Partitioning partitioning = original.getPartitioning();
			if (partitioning == null) {
				target.setPartitioning(null);
			} else if (target.getPartitioning() == null || !samePartitionKey(original, target)) {
				target.toPartitioning();
				target.getPartitioning().setPartitioningType(partitioning.getPartitioningType());
				target.getPartitioning().getPartitioningColumns().clear();
				partitioning.getPartitioningColumns().forEach(column -> {
					if (column.isExpression()) {
						target.getPartitioning().getPartitioningColumns().addExpression(column.getExpression());
					} else {
						target.getPartitioning().getPartitioningColumns().add(column.getName());
					}
				});
			}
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

	/** Specifics that a partition has on what comes from its parent. */
	private static final List<String> INHERITANCE_SPECIFICS = List.of(Postgres100TableReader.INHERITED_SPECIFIC,
			Postgres100TableReader.PARTITION_LOCAL_NOT_NULL_SPECIFIC,
			Postgres100TableReader.PARTITION_LOCAL_DEFAULT_SPECIFIC);

	/**
	 * Puts the marks of what comes from the parent, of the columns, constraints and
	 * indexes of the original table, on those of the same name of the target, so
	 * that a table that is attached or detached is not seen to change them. When a
	 * table becomes a partition, constraints and indexes that only exist on the
	 * target as inherited from the parent are dropped from the diff because
	 * {@code ATTACH PARTITION} creates them.
	 */
	private static void keepInherited(Table original, Table target) {
		boolean attaching = !isPartition(original) && isPartition(target);
		for (Column column : target.getColumns()) {
			Column before = original.getColumns().get(column.getName());
			keepSpecifics(before == null ? null : before.getSpecifics(), column.getSpecifics());
			if (column.getCheckConstraint() != null) {
				com.sqlapp.data.schemas.CheckConstraint beforeCheck = before == null ? null
						: before.getCheckConstraint();
				keepSpecifics(beforeCheck == null ? null : beforeCheck.getSpecifics(),
						column.getCheckConstraint().getSpecifics());
			}
		}
		List<com.sqlapp.data.schemas.Constraint> inheritedConstraints = new ArrayList<>();
		for (com.sqlapp.data.schemas.Constraint constraint : target.getConstraints()) {
			com.sqlapp.data.schemas.Constraint before = original.getConstraints().get(constraint.getName());
			if (attaching && before == null && isInherited(constraint.getSpecifics())) {
				inheritedConstraints.add(constraint);
			} else {
				keepSpecifics(before == null ? null : before.getSpecifics(), constraint.getSpecifics());
			}
		}
		inheritedConstraints.forEach(target.getConstraints()::remove);
		List<com.sqlapp.data.schemas.Index> inheritedIndexes = new ArrayList<>();
		for (com.sqlapp.data.schemas.Index index : target.getIndexes()) {
			com.sqlapp.data.schemas.Index before = original.getIndexes().get(index.getName());
			if (attaching && before == null && isInherited(index.getSpecifics())) {
				inheritedIndexes.add(index);
			} else {
				keepSpecifics(before == null ? null : before.getSpecifics(), index.getSpecifics());
			}
		}
		inheritedIndexes.forEach(target.getIndexes()::remove);
	}

	private static boolean isInherited(Map<String, String> specifics) {
		return "true".equalsIgnoreCase(specifics.get(Postgres100TableReader.INHERITED_SPECIFIC));
	}

	private static void keepSpecifics(Map<String, String> original, Map<String, String> target) {
		for (String key : INHERITANCE_SPECIFICS) {
			String value = original == null ? null : original.get(key);
			if (value == null) {
				target.remove(key);
			} else {
				target.put(key, value);
			}
		}
	}

	private static void copySpecific(Table original, Table target, String key) {
		String value = original.getSpecifics().get(key);
		if (value == null) {
			target.getSpecifics().remove(key);
		} else {
			target.getSpecifics().put(key, value);
		}
	}

	static final String PARTITION_BY_SPECIFIC = "postgres.partitionBy";

	private static void addChanges(Table original, Map<String, Table> originals, Table target,
			Map<String, Table> targets, List<Change> changes) {
		boolean originalPartition = isPartition(original);
		boolean targetPartition = isPartition(target);
		if (originalPartition || targetPartition) {
			String originalParent = originalPartition ? parentName(original) : null;
			String targetParent = targetPartition ? parentName(target) : null;
			if (!originalPartition || !targetPartition || !CommonUtils.eq(originalParent, targetParent)
					|| !sameBound(original, originals, target, targets)) {
				Kind kind = Kind.OTHER;
				if (!originalPartition && boundExpression(target) != null) {
					kind = Kind.ATTACH;
				} else if (!targetPartition) {
					kind = Kind.DETACH;
				}
				changes.add(new Change(qualified(target),
						originalPartition && targetPartition && CommonUtils.eq(originalParent, targetParent)
								? originalParent
								: (originalParent == null ? "(none)" : originalParent) + " -> "
										+ (targetParent == null ? "(none)" : targetParent),
						originalPartition ? boundOrUnknown(original) : "(not a partition)",
						targetPartition ? boundOrUnknown(target) : "(not a partition)", kind,
						kind == Kind.OTHER ? null : original, kind == Kind.OTHER ? null : target));
			}
		}
		if (!samePartitionKey(original, target)) {
			changes.add(new Change(qualified(target), null, partitionKey(original), partitionKey(target)));
		}
	}

	private static boolean isPartition(Table table) {
		PartitionParent parent = table.getPartitionParent();
		return parent != null && !CommonUtils.isEmpty(parent.getTableName());
	}

	private static String parentName(Table table) {
		PartitionParent parent = table.getPartitionParent();
		return qualified(parent.getSchemaName(), parent.getTableName());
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

	/**
	 * Returns the bound of a partition: the expression the reader kept
	 * ({@value Postgres100TableReader#PARTITION_BOUND_SPECIFIC}), or one made from
	 * the low and high values.
	 *
	 * @param table partition
	 * @return the bound, or {@code null} when there is none
	 */
	public static String boundExpression(Table table) {
		String bound = table.getSpecifics().get(Postgres100TableReader.PARTITION_BOUND_SPECIFIC);
		if (!CommonUtils.isEmpty(bound)) {
			return bound.trim();
		}
		PartitionParent parent = table.getPartitionParent();
		if (parent == null) {
			return null;
		}
		if (!CommonUtils.isEmpty(parent.getLowValue())) {
			if (CommonUtils.isEmpty(parent.getHighValue())) {
				return null;
			}
			return "FOR VALUES FROM (" + parent.getLowValue() + ") TO (" + parent.getHighValue() + ")";
		}
		if (!CommonUtils.isEmpty(parent.getHighValue())) {
			return "FOR VALUES IN (" + parent.getHighValue() + ")";
		}
		return null;
	}

	private static String boundOrUnknown(Table table) {
		String bound = boundExpression(table);
		return bound == null ? "(no bound)" : bound;
	}

	private static boolean sameBound(Table original, Map<String, Table> originals, Table target,
			Map<String, Table> targets) {
		String originalText = boundExpression(original);
		String targetText = boundExpression(target);
		if (originalText == null || targetText == null) {
			return originalText == null && targetText == null;
		}
		PartitionBound left = typed(PostgresPartitionBoundParser.parse(originalText), original, originals);
		PartitionBound right = typed(PostgresPartitionBoundParser.parse(targetText), target, targets);
		if (left == null || right == null || left.type() == PartitionBound.Type.UNKNOWN
				|| right.type() == PartitionBound.Type.UNKNOWN) {
			return normalize(originalText).equals(normalize(targetText));
		}
		return sameBound(left, right);
	}

	/**
	 * Returns the bound with values of the key column types, the bound as parsed
	 * when no type is known, or {@code null} when its values do not fit the key.
	 */
	private static PartitionBound typed(PartitionBound bound, Table partition, Map<String, Table> tables) {
		if (bound == null || (bound.type() != PartitionBound.Type.RANGE && bound.type() != PartitionBound.Type.LIST)) {
			return bound;
		}
		List<Class<?>> keyClasses = keyClasses(partition, tables);
		if (keyClasses == null) {
			return bound;
		}
		try {
			return bound.toTyped(keyClasses, StrictPartitionValueParser.getInstance());
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/**
	 * Returns the value class of each key column of the parent, {@code null} for an
	 * expression or a column of an unknown type, or {@code null} when the parent is
	 * not known.
	 */
	private static List<Class<?>> keyClasses(Table partition, Map<String, Table> tables) {
		PartitionParent partitionParent = partition.getPartitionParent();
		Table parent = tables.get(partitionParent.getSchemaName() + '\0' + partitionParent.getTableName());
		if (parent == null || parent.getPartitioning() == null) {
			return null;
		}
		List<String> names = new ArrayList<>();
		String partitionBy = parent.getSpecifics().get(PARTITION_BY_SPECIFIC);
		if (!CommonUtils.isEmpty(partitionBy)) {
			try {
				for (PostgresPartitionKeyParser.Element element : PostgresPartitionKeyParser.parse(partitionBy)) {
					names.add(element.isColumn() ? element.columnName() : null);
				}
			} catch (IllegalArgumentException e) {
				return null;
			}
		} else {
			parent.getPartitioning().getPartitioningColumns()
					.forEach(column -> names.add(column.isExpression() ? null : column.getName()));
		}
		if (names.isEmpty()) {
			return null;
		}
		List<Class<?>> classes = new ArrayList<>(names.size());
		for (String name : names) {
			Column column = name == null ? null : partition.getColumns().get(name);
			if (column == null && name != null) {
				column = parent.getColumns().get(name);
			}
			Class<?> valueClass = column == null ? null : PartitionKeyTypes.valueClassOf(column.getDataType());
			// Other types, such as text, keep their literal, which is compared as it is.
			classes.add(valueClass != null && PARSED_CLASSES.contains(valueClass) ? valueClass : null);
		}
		return classes;
	}

	/** Classes {@link StrictPartitionValueParser} reads. */
	private static final java.util.Set<Class<?>> PARSED_CLASSES = java.util.Set.of(java.time.LocalDate.class,
			java.time.LocalDateTime.class, java.time.OffsetDateTime.class, Integer.class, Long.class, BigDecimal.class);

	private static boolean sameBound(PartitionBound left, PartitionBound right) {
		if (left.type() != right.type()) {
			return false;
		}
		return switch (left.type()) {
		case DEFAULT -> true;
		case HASH ->
			CommonUtils.eq(left.modulus(), right.modulus()) && CommonUtils.eq(left.remainder(), right.remainder());
		case RANGE -> sameRow(left.lower(), right.lower()) && sameRow(left.upper(), right.upper());
		case LIST -> sameRows(left.listValues(), right.listValues());
		default -> false;
		};
	}

	/** LIST values are a set: their order does not matter. */
	private static boolean sameRows(List<List<PartitionBoundValue>> left, List<List<PartitionBoundValue>> right) {
		if (left.size() != right.size()) {
			return false;
		}
		List<List<PartitionBoundValue>> remaining = new ArrayList<>(right);
		for (List<PartitionBoundValue> row : left) {
			boolean found = false;
			for (int i = 0; i < remaining.size(); i++) {
				if (sameRow(row, remaining.get(i))) {
					remaining.remove(i);
					found = true;
					break;
				}
			}
			if (!found) {
				return false;
			}
		}
		return true;
	}

	private static boolean sameRow(List<PartitionBoundValue> left, List<PartitionBoundValue> right) {
		if (left.size() != right.size()) {
			return false;
		}
		for (int i = 0; i < left.size(); i++) {
			if (!sameValue(left.get(i), right.get(i))) {
				return false;
			}
		}
		return true;
	}

	private static boolean sameValue(PartitionBoundValue left, PartitionBoundValue right) {
		if (left.kind() != right.kind()) {
			return false;
		}
		if (left.kind() != PartitionBoundValue.Kind.VALUE) {
			return true;
		}
		if (left.isTyped() && right.isTyped()) {
			try {
				// date-times with an offset compare on the time line
				return left.compareTo(right) == 0;
			} catch (IllegalStateException e) {
				return false;
			}
		}
		if (left.literal() == null || right.literal() == null) {
			return java.util.Objects.equals(left.literal(), right.literal());
		}
		return sameLiteral(left.literal(), right.literal());
	}

	/** Untyped numbers compare by value, other literals as text. */
	private static boolean sameLiteral(String left, String right) {
		if (left.equals(right)) {
			return true;
		}
		try {
			return new BigDecimal(left).compareTo(new BigDecimal(right)) == 0;
		} catch (NumberFormatException e) {
			return false;
		}
	}

	private static boolean samePartitionKey(Table original, Table target) {
		Partitioning left = original.getPartitioning();
		Partitioning right = target.getPartitioning();
		if (left == null || right == null) {
			return left == null && right == null;
		}
		return normalize(partitionKey(original)).equals(normalize(partitionKey(target)));
	}

	private static String partitionKey(Table table) {
		Partitioning partitioning = table.getPartitioning();
		if (partitioning == null) {
			return "(not partitioned)";
		}
		String partitionBy = table.getSpecifics().get(PARTITION_BY_SPECIFIC);
		if (!CommonUtils.isEmpty(partitionBy)) {
			return "PARTITION BY " + partitionBy.trim();
		}
		StringBuilder builder = new StringBuilder("PARTITION BY ");
		builder.append(
				partitioning.getPartitioningType() == null ? "?" : partitioning.getPartitioningType().getSqlValue());
		builder.append(" (");
		for (int i = 0; i < partitioning.getPartitioningColumns().size(); i++) {
			if (i > 0) {
				builder.append(", ");
			}
			var column = partitioning.getPartitioningColumns().get(i);
			builder.append(column.isExpression() ? "(" + column.getExpression() + ")" : column.getName());
		}
		return builder.append(')').toString();
	}

	/**
	 * Normalizes SQL text outside quoted strings and quoted identifiers: case, and
	 * white space that does not separate two words.
	 */
	static String normalize(String text) {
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
