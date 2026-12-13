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
package com.sqlapp.data.db.dialect.hirdb.metadata;

import java.util.*;
import com.sqlapp.data.schemas.*;

/** Numeric RANGE/RANGE dictionary layout; not live verified without AHA. */
final class HiRDBMatrixLayout {
	record Cell(String first, String second, String area) {
	}

	record Key(String name, int divisions) {
	}

	boolean mixed;
	int hashKeyCount;
	String hashFunction;
	boolean fixedHash;
	final Map<Integer, String> hashKeys = new TreeMap<>();
	final List<Cell> cells = new ArrayList<>();
	final Map<Integer, Key> keys = new HashMap<>();

	void apply(Table table) {
		var one = keys.get(1);
		var two = keys.get(2);
		if (keys.size() != 2 || one == null || two == null || one.divisions() < 2 || two.divisions() < 2
				|| (long) one.divisions() * two.divisions() != cells.size())
			throw new IllegalStateException("Incomplete HiRDB matrix key/cell metadata: " + table.getName());
		if (mixed && (!"HASH1".equals(hashFunction) || hashKeys.isEmpty() || hashKeys.size() != hashKeyCount))
			throw new IllegalStateException("Missing HiRDB mixed-matrix hash metadata");
		var layout = new Partitioning(PartitioningType.Range)
				.setSubPartitioningType(mixed ? PartitioningType.Hash : PartitioningType.Range);
		layout.getPartitioningColumns().add(one.name());
		if (mixed) {
			hashKeys.values().forEach(layout.getSubPartitioningColumns()::add);
			table.getSpecifics().put("hirdb.SUB_HASH_NAME", hashFunction);
			if (fixedHash)
				table.getSpecifics().put("hirdb.SUB_FIX_HASH", "Y");
		} else
			layout.getSubPartitioningColumns().add(two.name());
		for (int r = 0; r < one.divisions(); r++) {
			var first = cells.get(r * two.divisions()).first();
			if ((r == one.divisions() - 1) != (first == null))
				throw new IllegalStateException("Invalid HiRDB terminal matrix row");
			var row = new Partition("P" + (r + 1)).setHighValue(first == null ? "MAXVALUE" : first)
					.setHighValueInclusive(true);
			for (int c = 0; c < two.divisions(); c++) {
				var cell = cells.get(r * two.divisions() + c);
				if (!Objects.equals(first, cell.first()) || !Objects.equals(cell.second(), cells.get(c).second())
						|| cell.area() == null
						|| (mixed ? cell.second() != null : (c == two.divisions() - 1) != (cell.second() == null)))
					throw new IllegalStateException("Inconsistent HiRDB matrix cell metadata");
				row.getSubPartitions()
						.add(new SubPartition("S" + (c + 1)).setTableSpaceName(cell.area())
								.setHighValue(mixed ? null : cell.second() == null ? "MAXVALUE" : cell.second())
								.setHighValueInclusive(true));
			}
			layout.getPartitions().add(row);
		}
		table.setPartitioning(layout);
	}
}
