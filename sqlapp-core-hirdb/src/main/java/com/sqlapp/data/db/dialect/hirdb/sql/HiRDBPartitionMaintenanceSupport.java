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
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

/** Shared logical-shape and dependent-placement validation for maintenance. */
final class HiRDBPartitionMaintenanceSupport {
	private HiRDBPartitionMaintenanceSupport() {
	}

	static Map<String, List<String>> storage(Table t) {
		var result = new LinkedHashMap<String, List<String>>();
		for (var c : t.getColumns()) {
			if (c.getDataType() == DataType.BLOB)
				result.put("COLUMN:" + c.getName(),
						HiRDBPlacementSupport.areas(c.getSpecifics(), "hirdb.LOB_PARTITION."));
			HiRDBColumnSupport.attributePartitions(c)
					.forEach((path, areas) -> result.put("ATTRIBUTE:" + c.getName() + ":" + path, areas));
		}
		for (var i : t.getIndexes()) {
			if (t.getConstraints().getUniqueConstraints().stream()
					.anyMatch(k -> Objects.equals(k.getIndexName(), i.getName())))
				continue;
			if (i.getIndexType() != null && i.getIndexType() != IndexType.BTree
					&& i.getIndexType() != IndexType.Clustered && i.getIndexType() != IndexType.Xml
					&& i.getIndexType() != IndexType.Other)
				throw new UnsupportedOperationException(
						"Partition maintenance supports only B-tree, cluster and MASTER.IXXML index placement");
			HiRDBIndexPlacementSupport.validate(i, t);
			var areas = new ArrayList<String>();
			for (var row : i.getPartitioning().getPartitions())
				if (t.getPartitioning().getSubPartitioningType() != null)
					row.getSubPartitions().forEach(c -> areas.add(c.getTableSpaceName()));
				else
					areas.add(row.getTableSpaceName());
			String key = i.getIndexType() == IndexType.Clustered ? "CLUSTER KEY" : "INDEX:" + i.getName();
			if (result.putIfAbsent(key, areas) != null)
				throw new IllegalArgumentException("Duplicate dependent storage identity");
		}
		for (var c : t.getConstraints()) {
			if (!(c instanceof UniqueConstraint k) || !k.isPrimaryKey())
				throw new UnsupportedOperationException("Maintenance currently supports only primary-key constraints");
			HiRDBConstraintSupport.validate(k);
			if (k.getIndexType() != null && k.getIndexType() != IndexType.BTree
					&& k.getIndexType() != IndexType.Clustered)
				throw new UnsupportedOperationException("Unsupported primary-key index type");
			result.put(k.getIndexType() == IndexType.Clustered ? "PRIMARY CLUSTER KEY" : "PRIMARY KEY",
					HiRDBPlacementSupport.areas(k.getSpecifics(), "hirdb.RDAREA_PARTITION."));
		}
		int expected = HiRDBPlacementSupport.count(t);
		result.forEach((k, v) -> {
			if (v.size() != expected)
				throw new IllegalArgumentException("Incomplete dependent placement: " + k);
		});
		return result;
	}

	static Table logical(Table t) {
		var copy = t.clone();
		copy.setPartitioning(null);
		for (var c : copy.getColumns())
			c.getSpecifics().keySet().removeIf(
					k -> k.startsWith("hirdb.LOB_PARTITION.") || k.startsWith("hirdb.LOB_ATTRIBUTE_PARTITION."));
		for (var i : copy.getIndexes())
			if (i.getPartitioning() != null) {
				i.getPartitioning().getPartitions().clear();
				i.getPartitioning().setPartitionSize(null);
			}
		for (var c : copy.getConstraints())
			c.getSpecifics().keySet().removeIf(k -> k.startsWith("hirdb.RDAREA_PARTITION."));
		return copy;
	}
}
