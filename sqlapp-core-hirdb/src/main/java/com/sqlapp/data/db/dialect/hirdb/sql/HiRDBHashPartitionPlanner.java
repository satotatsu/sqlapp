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

import java.util.*;
import com.sqlapp.data.db.dialect.hirdb.*;
import com.sqlapp.data.schemas.*;

/** Canonical-model planner for coordinated single-dimensional HASH append. */
public final class HiRDBHashPartitionPlanner {
	private HiRDBHashPartitionPlanner() {
	}

	/**
	 * Plans appended RD areas while preserving all logical definitions and old
	 * placement.
	 *
	 * @param dialect
	 *            identifier quoting dialect
	 * @param original
	 *            current complete table
	 * @param target
	 *            target complete table
	 * @return ordered SQL and explicit rebalance requirement
	 */
	public static HiRDBHashPartitionChangePlan plan(HiRDB dialect, Table original, Table target) {
		return plan(dialect, original, target, dialect::createSqlBuilder, true);
	}

	static HiRDBHashPartitionChangePlan plan(HiRDB dialect, Table original, Table target,
			java.util.function.Supplier<? extends com.sqlapp.util.AbstractSqlBuilder<?>> builders,
			boolean decorateSchemaName) {
		for (var t : List.of(original, target)) {
			HiRDBPartitionSupport.validate(t);
			var p = t.getPartitioning();
			if (p == null || p.getPartitioningType() != PartitioningType.Hash || p.getSubPartitioningType() != null)
				throw new UnsupportedOperationException(
						"HiRDB ADD RDAREA requires a one-dimensional HASH table; matrix HASH axes cannot be expanded by this operation");
			for (var c : t.getColumns())
				HiRDBSqlSupport.validateColumn(c);
			for (var index : t.getIndexes())
				if (index.getIndexType() == IndexType.Xml || index.getIndexType() == IndexType.Other)
					dialect.createSqlFactoryRegistry().createSql(index, com.sqlapp.data.db.sql.SqlType.CREATE);
		}
		var before = original.getPartitioning();
		var after = target.getPartitioning();
		int count = before.getPartitions().size(), total = after.getPartitions().size();
		var oldShape = before.clone();
		var newShape = after.clone();
		oldShape.getPartitions().clear();
		newShape.getPartitions().clear();
		oldShape.setPartitionSize(null);
		newShape.setPartitionSize(null);
		if (total <= count || !oldShape.equals(newShape) || !HiRDBPartitionMaintenanceSupport.logical(original)
				.equals(HiRDBPartitionMaintenanceSupport.logical(target)))
			throw new UnsupportedOperationException("HASH append cannot combine logical, routing or option changes");
		boolean rebalance = original.getSpecifics().getOrDefault("hirdb.HASH_NAME", "HASH1").matches("HASH[A-F]");
		if ("Y".equals(original.getSpecifics().get("hirdb.FIX_HASH")) && !rebalance)
			throw new UnsupportedOperationException(
					"Non-rebalancing FIX HASH append requires an empty table and is not generated automatically");
		var oldAreas = before.getPartitions().stream().map(Partition::getTableSpaceName).toList();
		var newAreas = after.getPartitions().stream().map(Partition::getTableSpaceName).toList();
		if (!oldAreas.equals(newAreas.subList(0, count)))
			throw new UnsupportedOperationException("Existing HASH RD-area order changed");
		if (new HashSet<>(newAreas).size() != total)
			throw new IllegalArgumentException("HASH maintenance requires distinct table RD areas");
		var oldStorage = HiRDBPartitionMaintenanceSupport.storage(original);
		var newStorage = HiRDBPartitionMaintenanceSupport.storage(target);
		if (!oldStorage.keySet().equals(newStorage.keySet()))
			throw new IllegalArgumentException("Dependent storage set changed");
		oldStorage.forEach((key, areas) -> {
			if (!areas.equals(newStorage.get(key).subList(0, count)))
				throw new IllegalArgumentException("Existing HASH dependent placement changed: " + key);
		});
		var sql = new ArrayList<String>();
		for (int n = count; n < total; n++) {
			var b = builders.get();
			b._add("ALTER TABLE ").name(target, decorateSchemaName)._add(" ADD RDAREA ").name(newAreas.get(n));
			boolean columns = false, indexes = false;
			for (var column : target.getColumns()) {
				var attributes = HiRDBColumnSupport.attributePartitions(column);
				if (attributes.isEmpty())
					continue;
				b._add(columns ? ", " : " FOR COLUMN ").name(column.getName())._add(" ALLOCATE(");
				columns = true;
				int attribute = 0;
				for (var entry : attributes.entrySet()) {
					b.comma(attribute++ > 0);
					int level = 0;
					for (String component : entry.getKey().split("\\.\\.")) {
						if (level++ > 0)
							b._add("..");
						b.name(component);
					}
					b._add(" IN (").name(entry.getValue().get(n))._add(")");
				}
				b._add(")");
			}
			for (var e : newStorage.entrySet()) {
				String key = e.getKey();
				if (key.startsWith("ATTRIBUTE:"))
					continue;
				if (key.startsWith("COLUMN:")) {
					b._add(columns ? ", " : " FOR COLUMN ").name(key.substring(7));
					columns = true;
				} else if (key.startsWith("INDEX:")) {
					b._add(indexes ? ", " : " FOR INDEX ").name(key.substring(6));
					indexes = true;
				} else
					b._add(" FOR ")._add(key);
				b._add(" IN (").name(e.getValue().get(n))._add(")");
			}
			sql.add(b.toString());
		}
		return new HiRDBHashPartitionChangePlan(sql, newAreas.subList(count, total), rebalance);
	}
}
