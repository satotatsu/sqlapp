/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.schemas;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.Function;

import com.sqlapp.util.CommonUtils;

public final class TableInsertOrderSorter {

	private TableInsertOrderSorter() {
	}

	private static class TableComparator<T> implements Comparator<T> {
		private final Function<T, Table> func;
		private final Collection<T> tables;

		TableComparator(Collection<T> tables, Function<T, Table> func) {
			this.tables = tables;
			this.func = func;
		}

		@Override
		public int compare(T o1, T o2) {
			Table table1 = func.apply(o1);
			Table table2 = func.apply(o2);
			if (!hasDependency(table1)) {
				if (!hasDependency(table2)) {
					return CommonUtils.compare(table1.getName().toUpperCase(), table2.getName().toUpperCase());
				}
			}
			return 0;
		}

		private boolean hasDependency(Table table) {
			Table partitionParent = partitionParent(table);
			if (partitionParent != null
					&& tables.stream().anyMatch(item -> isSamePartitionParent(func.apply(item), partitionParent))) {
				return true;
			}
			return table.getConstraints().getForeignKeyConstraints().stream().map(ForeignKeyConstraint::getRelatedTable)
					.filter(parent -> parent != null && !SchemaUtils.isSameTable(parent, table))
					.anyMatch(parent -> tables.stream()
							.anyMatch(item -> SchemaUtils.isSameTable(func.apply(item), parent)));
		}
	}

	/**
	 * @param table table
	 * @return the parent of a partition, which may only carry the schema and table
	 *         names, or {@code null}
	 */
	private static Table partitionParent(Table table) {
		PartitionParent partitionParent = table.getPartitionParent();
		if (partitionParent == null || CommonUtils.isEmpty(partitionParent.getTableName())) {
			return null;
		}
		Table parent = new Table(partitionParent.getTableName()).setSchemaName(partitionParent.getSchemaName());
		if (partitionParent.getTable() != null) {
			parent.setCatalogName(partitionParent.getTable().getCatalogName());
		}
		return parent;
	}

	/**
	 * Matches a partition parent, which the reader keeps with schema and table
	 * names only, against a table. The catalog is compared only when both have one.
	 */
	private static boolean isSamePartitionParent(Table table, Table parent) {
		if (table.getCatalogName() != null && parent.getCatalogName() != null
				&& !CommonUtils.eqIgnoreCase(table.getCatalogName(), parent.getCatalogName())) {
			return false;
		}
		if (table.getSchemaName() != null && parent.getSchemaName() != null
				&& !CommonUtils.eqIgnoreCase(table.getSchemaName(), parent.getSchemaName())) {
			return false;
		}
		return CommonUtils.eqIgnoreCase(table.getName(), parent.getName());
	}

	public static <T> List<T> sort(Collection<T> tables, Function<T, Table> func) {
		List<T> sorted = sortInternal(tables, func);
		Collections.sort(sorted, new TableComparator<T>(tables, func));
		return sorted;
	}

	public static <T> List<T> reverse(Collection<T> tables, Function<T, Table> func) {
		List<T> sorted = sort(tables, func);
		Collections.reverse(sorted);
		return sorted;
	}

	private static <T> List<T> sortInternal(Collection<T> tables, Function<T, Table> func) {
		Map<T, Integer> indegree = new LinkedHashMap<>();
		Map<T, Set<T>> graph = new LinkedHashMap<>();
		for (T table : tables) {
			indegree.put(table, 0);
			graph.put(table, new LinkedHashSet<>());
		}
		//
		// FK
		// Parent -> Child
		//
		for (T child : tables) {
			Table table = func.apply(child);
			List<ForeignKeyConstraint> fks = table.getConstraints().getForeignKeyConstraints(
					fk -> fk.getRelatedTable() != null && !SchemaUtils.isSameTable(fk.getRelatedTable(), table));
			for (ForeignKeyConstraint fk : fks) {
				Table parent = fk.getRelatedTable();
				for (T parentNode : tables) {
					if (!SchemaUtils.isSameTable(func.apply(parentNode), parent)) {
						continue;
					}
					if (graph.get(parentNode).add(child)) {
						indegree.put(child, indegree.get(child) + 1);
					}
				}
			}
		}
		//
		// Partition
		// Parent -> Partition
		//
		for (T child : tables) {
			Table parent = partitionParent(func.apply(child));
			if (parent == null) {
				continue;
			}
			for (T parentNode : tables) {
				if (parentNode == child || !isSamePartitionParent(func.apply(parentNode), parent)) {
					continue;
				}
				if (graph.get(parentNode).add(child)) {
					indegree.put(child, indegree.get(child) + 1);
				}
			}
		}
		Queue<T> queue = new ArrayDeque<>();
		for (Map.Entry<T, Integer> e : indegree.entrySet()) {
			if (e.getValue() == 0) {
				queue.add(e.getKey());
			}
		}
		List<T> result = new ArrayList<>(tables.size());
		while (!queue.isEmpty()) {
			T parent = queue.remove();
			result.add(parent);
			for (T child : graph.get(parent)) {
				int count = indegree.get(child) - 1;
				indegree.put(child, count);
				if (count == 0) {
					queue.add(child);
				}
			}
		}
		//
		// cycle tables
		//
		if (result.size() != tables.size()) {
			for (T table : tables) {
				if (!result.contains(table)) {
					result.add(table);
				}
			}
		}
		return result;
	}

}
