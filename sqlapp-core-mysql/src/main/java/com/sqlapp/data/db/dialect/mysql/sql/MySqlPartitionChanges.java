/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.sql;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DbObject;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.EqualsHandler;
import com.sqlapp.data.schemas.PartitionParent;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * Partition membership changes of a MySQL schema difference. Partitions take
 * part only when they are compared (see
 * {@link DefaultSchemaEqualsHandler#setComparePartitions(boolean)}).
 * <p>
 * MySQL has no {@code DETACH PARTITION} or declarative {@code ATTACH PARTITION}
 * statement. Any change to {@link Table#getPartitionParent()} is explicitly
 * reported as {@code UNSUPPORTED}: by default SQL generation stops with an
 * {@link UnsupportedOperationException} listing every change; with
 * {@link DefaultSchemaEqualsHandler#setSkipPartitionChanges(boolean)} each
 * unsupported change is written as a {@link SqlType#COMMENT} starting with
 * {@code -- UNSUPPORTED:} and the remaining table changes proceed.
 * </p>
 */
public final class MySqlPartitionChanges {

	private MySqlPartitionChanges() {
	}

	/** What kind of partition membership change was found. */
	public enum Kind {
		/** A partition stops being a partition ({@code DETACH PARTITION}). */
		DETACH,
		/** An existing table becomes a partition ({@code ATTACH PARTITION}). */
		ATTACH,
		/** A partition changed its parent or bound. */
		OTHER
	}

	/**
	 * A partition membership change detected between two tables.
	 *
	 * @param table    table name, with its schema when present
	 * @param parent   parent table before and after
	 * @param before   bound before
	 * @param after    bound after
	 * @param kind     kind of membership change
	 * @param original table before
	 * @param target   table after
	 */
	public record Change(String table, String parent, String before, String after, Kind kind, Table original,
			Table target) {

		@Override
		public String toString() {
			return kind + " partition " + table + " of " + parent + ": " + before + " -> " + after;
		}
	}

	/**
	 * Result of resolving partition membership changes for a difference.
	 *
	 * @param comments warning/unsupported comments to prepend when skipped
	 * @param handled  {@code true} when changes were skipped and original
	 *                 {@link PartitionParent} values should be kept before
	 *                 generating the remaining SQL
	 */
	public record Resolution(List<SqlOperation> comments, boolean handled) {
	}

	/**
	 * Resolves partition membership changes for a MySQL difference.
	 *
	 * @param difference the difference SQL is generated for
	 * @param changes    changes found for it
	 * @param dialect    dialect of the SQL
	 * @return resolution containing {@code -- UNSUPPORTED:} comments when skipped
	 * @throws UnsupportedOperationException when unsupported changes exist and are
	 *                                       not skipped
	 */
	public static Resolution resolve(DbObjectDifference difference, List<Change> changes, Dialect dialect) {
		if (!DefaultSchemaEqualsHandler.isComparePartitions(difference) || changes.isEmpty()) {
			return new Resolution(List.of(), false);
		}
		String product = dialect != null && !CommonUtils.isEmpty(dialect.getProductName()) ? dialect.getProductName()
				: "MySQL";
		if (!DefaultSchemaEqualsHandler.isSkipPartitionChanges(difference)) {
			boolean hasDetach = changes.stream().anyMatch(change -> change.kind() == Kind.DETACH);
			boolean hasAttach = changes.stream().anyMatch(change -> change.kind() == Kind.ATTACH);
			StringBuilder builder = new StringBuilder("UNSUPPORTED: ").append(product);
			if (hasDetach && !hasAttach) {
				builder.append(" does not support DETACH PARTITION in schema diff.");
			} else if (hasAttach && !hasDetach) {
				builder.append(" does not support ATTACH PARTITION in schema diff.");
			} else {
				builder.append(
						" does not support partition membership changes (ATTACH/DETACH PARTITION) in schema diff.");
			}
			builder.append(
					" Use partition maintenance (planPartitionMaintenance/applyPartitionMaintenance) or set skipPartitionChanges on the equals handler to leave them out with a comment:");
			for (Change change : changes) {
				builder.append("\n  ").append(change);
			}
			throw new UnsupportedOperationException(builder.toString());
		}
		List<SqlOperation> comments = new ArrayList<>(changes.size());
		for (Change change : changes) {
			String reason = switch (change.kind()) {
			case DETACH -> product + " does not support DETACH PARTITION";
			case ATTACH -> product + " does not support ATTACH PARTITION";
			case OTHER -> product + " does not support changing partition parent or bound via schema diff";
			};
			comments.add(new SqlOperation("-- UNSUPPORTED: " + reason + ", " + change.toString().replace('\n', ' '),
					SqlType.COMMENT, change.original(), change.target()));
		}
		return new Resolution(comments, true);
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
				addChange(entry.getValue(), target, changes);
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
		addChange(original, target, changes);
		return changes;
	}

	/**
	 * Copies the original {@link PartitionParent} onto each matching target table
	 * so that skipped changes are not processed again by downstream factories.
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

	private static List<Table> tables(Collection<Schema> schemas) {
		List<Table> tables = new ArrayList<>();
		for (Schema schema : schemas) {
			tables.addAll(schema.getTables());
		}
		return tables;
	}

	private static void addChange(Table original, Table target, List<Change> changes) {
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
				&& CommonUtils.eq(originalBound, targetBound)) {
			return;
		}
		Kind kind;
		if (originalPartition && !targetPartition) {
			kind = Kind.DETACH;
		} else if (!originalPartition) {
			kind = Kind.ATTACH;
		} else {
			kind = Kind.OTHER;
		}
		String parentSummary = originalPartition && targetPartition && CommonUtils.eq(originalParent, targetParent)
				? originalParent
				: (originalParent == null ? "(none)" : originalParent) + " -> "
						+ (targetParent == null ? "(none)" : targetParent);
		changes.add(new Change(qualified(target), parentSummary, originalBound, targetBound, kind, original, target));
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
}
