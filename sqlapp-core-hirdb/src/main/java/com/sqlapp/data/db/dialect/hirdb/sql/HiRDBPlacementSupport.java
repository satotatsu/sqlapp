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
import com.sqlapp.util.AbstractSqlBuilder;

/** Ordered native RD-area lists retained in vendor specifics. */
final class HiRDBPlacementSupport {
	private HiRDBPlacementSupport() {
	}

	static List<String> areas(Map<String, String> values, String prefix) {
		var sorted = new TreeMap<Integer, String>();
		values.forEach((key, value) -> {
			if (key.startsWith(prefix)) {
				String ordinal = key.substring(prefix.length());
				if (!ordinal.matches("[1-9][0-9]*") || value == null || value.isBlank())
					throw new IllegalArgumentException("Invalid HiRDB RD-area placement: " + key);
				int n = Integer.parseInt(ordinal);
				if (sorted.putIfAbsent(n, value) != null)
					throw new IllegalArgumentException("Duplicate placement ordinal");
			}
		});
		if (!sorted.isEmpty() && sorted.lastKey() != sorted.size())
			throw new IllegalArgumentException("Missing HiRDB RD-area ordinal");
		return new ArrayList<>(sorted.values());
	}

	static int count(com.sqlapp.data.schemas.Table table) {
		if (table == null || table.getPartitioning() == null)
			return 1;
		var p = table.getPartitioning();
		if (p.getSubPartitioningType() == null)
			return p.getPartitions().size();
		return p.getPartitions().stream().mapToInt(v -> v.getSubPartitions().size()).sum();
	}

	static void append(List<String> areas, com.sqlapp.data.schemas.Table table, AbstractSqlBuilder<?> b) {
		if (table == null || table.getPartitioning() == null
				|| table.getPartitioning().getSubPartitioningType() == null) {
			append(areas, b);
			return;
		}
		if (areas.size() != count(table))
			throw new IllegalArgumentException("HiRDB matrix placement count differs from table");
		b._add(" IN (");
		int n = 0, r = 0;
		for (var row : table.getPartitioning().getPartitions()) {
			b.comma(r++ > 0)._add("(");
			int c = 0;
			for (var cell : row.getSubPartitions())
				b.comma(c++ > 0).name(areas.get(n++));
			b._add(")");
		}
		b._add(")");
	}

	static void append(List<String> areas, AbstractSqlBuilder<?> b) {
		b._add(" IN (");
		int n = 0;
		for (String area : areas)
			b.comma(n++ > 0)._add("(").name(area)._add(")");
		b._add(")");
	}
}
