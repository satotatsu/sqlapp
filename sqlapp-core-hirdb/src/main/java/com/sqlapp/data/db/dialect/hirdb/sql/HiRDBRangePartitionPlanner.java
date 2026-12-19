/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb.sql;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.IntStream;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.hirdb.HiRDB;
import com.sqlapp.data.db.dialect.hirdb.HiRDBRangePartitionChangePlan;
import com.sqlapp.data.schemas.*;
import com.sqlapp.util.AbstractSqlBuilder;

/** Document-based numeric RANGE split/merge and coordinated storage planner. */
public final class HiRDBRangePartitionPlanner {
	private HiRDBRangePartitionPlanner() {
	}

	/**
	 * Plans a single-axis split/merge and all modeled dependent placements.
	 *
	 * @param dialect
	 *            identifier quoting dialect
	 * @param original
	 *            complete current table model
	 * @param target
	 *            desired layout, with unchanged logical definitions
	 * @return SQL and exact table/dependent data deletion and destination scope
	 */
	public static HiRDBRangePartitionChangePlan plan(HiRDB dialect, Table original, Table target) {
		Objects.requireNonNull(original);
		Objects.requireNonNull(target);
		var before = layout(original);
		var after = layout(target);
		boolean matrix = before.matrix;
		if (matrix != after.matrix)
			throw new IllegalArgumentException("Cannot change partitioning kind");
		int axis;
		if (before.rows != after.rows && before.cols == after.cols)
			axis = 0;
		else if (matrix && before.cols != after.cols && before.rows == after.rows)
			axis = 1;
		else
			throw new UnsupportedOperationException("RANGE maintenance changes exactly one axis by split or merge");
		if (axis == 1 && original.getPartitioning().getSubPartitioningType() == PartitioningType.Hash)
			throw new UnsupportedOperationException(
					"HiRDB CHANGE RDAREA cannot split or merge a HASH axis (Version 10 SQL reference, page 684)");
		var oldShape = original.getPartitioning().clone();
		var newShape = target.getPartitioning().clone();
		oldShape.getPartitions().clear();
		newShape.getPartitions().clear();
		oldShape.setPartitionSize(null);
		newShape.setPartitionSize(null);
		if (!oldShape.equals(newShape))
			throw new IllegalArgumentException("Cannot change routing keys or partitioning kind");
		if (!HiRDBPartitionMaintenanceSupport.logical(original)
				.equals(HiRDBPartitionMaintenanceSupport.logical(target)))
			throw new IllegalArgumentException(
					"Partition maintenance cannot combine logical or physical-option changes");
		var oldBounds = bounds(original, axis);
		var newBounds = bounds(target, axis);
		var otherOld = bounds(original, 1 - axis);
		var otherNew = bounds(target, 1 - axis);
		if (!otherOld.equals(otherNew))
			throw new IllegalArgumentException("Only one axis may change");
		int start = 0, oldEnd = oldBounds.size(), newEnd = newBounds.size();
		while (start < oldEnd && start < newEnd && oldBounds.get(start).equals(newBounds.get(start))
				&& slice(before, axis, start, start + 1).equals(slice(after, axis, start, start + 1)))
			start++;
		while (oldEnd > start && newEnd > start && oldBounds.get(oldEnd - 1).equals(newBounds.get(newEnd - 1))
				&& slice(before, axis, oldEnd - 1, oldEnd).equals(slice(after, axis, newEnd - 1, newEnd))) {
			oldEnd--;
			newEnd--;
		}
		int oldCount = oldEnd - start, newCount = newEnd - start;
		if (!(oldCount == 1 && newCount >= 2 && newCount <= 16 || newCount == 1 && oldCount >= 2 && oldCount <= 16))
			throw new UnsupportedOperationException(
					"RANGE maintenance requires one split 1-to-2..16 or merge 2..16-to-1");
		if (!oldBounds.get(oldEnd - 1).equals(newBounds.get(newEnd - 1)))
			throw new IllegalArgumentException("Affected interval final boundary must remain unchanged");
		var b = dialect.createSqlBuilder();
		b._add("ALTER TABLE ").name(original, true)._add(" CHANGE RDAREA ");
		if (matrix) {
			b._add("MULTIDIM (").name((axis == 0 ? original.getPartitioning().getPartitioningColumns()
					: original.getPartitioning().getSubPartitioningColumns()).getFirst().getName()).space();
		}
		appendBounds(b, oldBounds.subList(start, oldEnd));
		if (matrix) {
			b._add(") AT ");
			appendBounds(b, newBounds.subList(start, newEnd));
		}
		b._add(" INTO ");
		var destinations = slice(after, axis, start, newEnd);
		if (matrix)
			appendGrid(b, destinations, axis == 0 ? newCount : after.rows, axis == 0 ? after.cols : newCount);
		else if (newCount == 1)
			b.name(destinations.getFirst());
		else {
			b._add("(");
			for (int n = 0; n < newCount; n++) {
				b.comma(n > 0)._add("(").name(destinations.get(n))._add(")");
				if (n < newCount - 1)
					b.space()._add(newBounds.get(start + n));
			}
			b._add(")");
		}
		var oldStorage = HiRDBPartitionMaintenanceSupport.storage(original);
		var newStorage = HiRDBPartitionMaintenanceSupport.storage(target);
		if (!oldStorage.keySet().equals(newStorage.keySet()))
			throw new IllegalArgumentException("Dependent storage set changed");
		var purgedDependents = new LinkedHashMap<String, List<String>>();
		var destinationDependents = new LinkedHashMap<String, List<String>>();
		boolean columnClause = false;
		for (var e : oldStorage.entrySet()) {
			String key = e.getKey();
			var oldAreas = e.getValue();
			var newAreas = newStorage.get(key);
			distinct(oldAreas);
			distinct(newAreas);
			if (!outside(before, oldAreas, axis, start, oldEnd).equals(outside(after, newAreas, axis, start, newEnd)))
				throw new IllegalArgumentException("Unchanged partition storage moved: " + key);
			var oldPart = withAreas(before, oldAreas);
			var newPart = withAreas(after, newAreas);
			var selected = slice(newPart, axis, start, newEnd);
			if (key.startsWith("COLUMN:")) {
				if (columnClause)
					b._add(", ");
				else
					b._add(" FOR COLUMN ");
				b.name(key.substring(7));
				columnClause = true;
			} else {
				b._add(" FOR ");
				if (key.startsWith("INDEX:"))
					b._add("INDEX ").name(key.substring(6));
				else
					b._add(key);
			}
			b._add(" INTO ");
			if (matrix)
				appendGrid(b, selected, axis == 0 ? newCount : after.rows, axis == 0 ? after.cols : newCount);
			else
				appendLinear(b, selected);
			purgedDependents.put(key, slice(oldPart, axis, start, oldEnd));
			destinationDependents.put(key, selected);
		}
		return new HiRDBRangePartitionChangePlan(b.toString(), slice(before, axis, start, oldEnd), destinations,
				purgedDependents, destinationDependents);
	}

	private record Layout(boolean matrix, int rows, int cols, List<String> areas) {
	}

	private static Layout layout(Table t) {
		HiRDBPartitionSupport.validate(t);
		var p = t.getPartitioning();
		if (p == null || p.getPartitioningType() != PartitioningType.Range)
			throw new UnsupportedOperationException(
					"Maintenance requires numeric RANGE or RANGE/RANGE-HASH matrix partitioning");
		for (var c : t.getColumns()) {
			if (Set.of(DataType.SQLXML, DataType.STRUCT, DataType.OTHER).contains(c.getDataType())
					|| c.getSpecifics().containsKey("hirdb.UDT_NAME"))
				throw new UnsupportedOperationException(
						"Native CHANGE RDAREA does not support abstract data type columns");
			HiRDBSqlSupport.validateColumn(c);
		}
		boolean matrix = p.getSubPartitioningType() != null;
		var areas = new ArrayList<String>();
		for (var row : p.getPartitions())
			if (matrix)
				row.getSubPartitions().forEach(c -> areas.add(c.getTableSpaceName()));
			else
				areas.add(row.getTableSpaceName());
		distinct(areas);
		return new Layout(matrix, p.getPartitions().size(),
				matrix ? p.getPartitions().getFirst().getSubPartitions().size() : 1, areas);
	}

	private static void distinct(List<String> areas) {
		if (areas.stream().anyMatch(a -> a == null || a.isBlank()) || new HashSet<>(areas).size() != areas.size())
			throw new IllegalArgumentException("Maintenance requires complete distinct RD areas for exact purge scope");
	}

	private static List<String> bounds(Table t, int axis) {
		var p = t.getPartitioning();
		if (axis == 1 && p.getSubPartitioningType() == null)
			return List.of("MAX");
		if (axis == 1 && p.getSubPartitioningType() == PartitioningType.Hash)
			return Collections.nCopies(p.getPartitions().getFirst().getSubPartitions().size(), "HASH");
		return axis == 0 ? p.getPartitions().stream().map(HiRDBRangePartitionPlanner::boundary).toList()
				: p.getPartitions().getFirst().getSubPartitions().stream().map(HiRDBRangePartitionPlanner::boundary)
						.toList();
	}

	private static String boundary(AbstractPartition<?> p) {
		return "MAXVALUE".equals(p.getHighValue()) ? "MAX"
				: new BigDecimal(p.getHighValue()).stripTrailingZeros().toPlainString();
	}

	private static List<Integer> positions(Layout l, int axis, int start, int end) {
		return IntStream.range(0, l.rows * l.cols).filter(n -> {
			int v = axis == 0 ? n / l.cols : n % l.cols;
			return v >= start && v < end;
		}).boxed().toList();
	}

	private static List<String> slice(Layout l, int axis, int start, int end) {
		return positions(l, axis, start, end).stream().map(l.areas::get).toList();
	}

	private static List<String> outside(Layout l, List<String> areas, int axis, int start, int end) {
		var selected = new HashSet<>(positions(l, axis, start, end));
		return IntStream.range(0, areas.size()).filter(n -> !selected.contains(n)).mapToObj(areas::get).toList();
	}

	private static Layout withAreas(Layout l, List<String> a) {
		return new Layout(l.matrix, l.rows, l.cols, a);
	}

	private static void appendBounds(AbstractSqlBuilder<?> b, List<String> bounds) {
		b._add("(");
		for (int n = 0; n < bounds.size(); n++)
			b.comma(n > 0)._add("(")._add(bounds.get(n))._add(")");
		b._add(")");
	}

	private static void appendLinear(AbstractSqlBuilder<?> b, List<String> areas) {
		if (areas.size() == 1)
			b.name(areas.getFirst());
		else {
			b._add("(");
			for (int n = 0; n < areas.size(); n++)
				b.comma(n > 0)._add("(").name(areas.get(n))._add(")");
			b._add(")");
		}
	}

	private static void appendGrid(AbstractSqlBuilder<?> b, List<String> areas, int rows, int cols) {
		b._add("(");
		for (int r = 0; r < rows; r++) {
			b.comma(r > 0)._add("(");
			for (int c = 0; c < cols; c++)
				b.comma(c > 0).name(areas.get(r * cols + c));
			b._add(")");
		}
		b._add(")");
	}
}
