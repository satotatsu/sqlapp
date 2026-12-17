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
import com.sqlapp.data.schemas.*;
import com.sqlapp.util.AbstractSqlBuilder;

/** Validates and emits physical index RD-area grids without routing keys. */
final class HiRDBIndexPlacementSupport {
	private HiRDBIndexPlacementSupport() {
	}

	static void validate(Index index, Table table) {
		var p = index.getPartitioning();
		if (p != null && table != null && table.getTableType() == Table.TableType.Temporary)
			throw new UnsupportedOperationException("HiRDB temporary indexes cannot specify RD-area placement");
		boolean divided = table != null && table.getPartitioning() != null;
		if (p == null) {
			if (divided)
				throw new IllegalArgumentException("HiRDB divided index requires explicit RD-area layout");
			return;
		}
		if (index.getTableSpaceName() != null || p.getPartitioningType() != null || p.getSubPartitioningType() != null
				|| !p.getPartitioningColumns().isEmpty() || !p.getSubPartitioningColumns().isEmpty()
				|| p.getExpression() != null || p.getPartitionScheme() != null || p.getSubPartitionSize() != null
				|| p.getPartitions().size() < 2)
			throw new IllegalArgumentException(
					"HiRDB index placement must contain only ordered RD areas or a rectangular grid");
		boolean matrix = !p.getPartitions().getFirst().getSubPartitions().isEmpty();
		int width = matrix ? p.getPartitions().getFirst().getSubPartitions().size() : 1;
		if (matrix && width < 2)
			throw new IllegalArgumentException("HiRDB matrix index requires at least two cells per row");
		if ((long) p.getPartitions().size() * width > 4096)
			throw new IllegalArgumentException("HiRDB index layout exceeds 4096 cells");
		for (var row : p.getPartitions()) {
			options(row);
			if (matrix) {
				if (row.getTableSpaceName() != null || row.getSubPartitions().size() != width)
					throw new IllegalArgumentException(
							"HiRDB index rows require uniform cell counts and no parent RD area");
				for (var cell : row.getSubPartitions()) {
					options(cell);
					area(cell.getTableSpaceName());
				}
			} else {
				if (!row.getSubPartitions().isEmpty())
					throw new IllegalArgumentException("Mixed linear/matrix index placement");
				area(row.getTableSpaceName());
			}
		}
		if (divided) {
			var target = table.getPartitioning();
			boolean targetMatrix = target.getSubPartitioningType() != null;
			if (matrix != targetMatrix || p.getPartitions().size() != target.getPartitions().size())
				throw new IllegalArgumentException("HiRDB index/table layout shapes differ");
			if (matrix)
				for (int n = 0; n < p.getPartitions().size(); n++)
					if (p.getPartitions().get(n).getSubPartitions().size() != target.getPartitions().get(n)
							.getSubPartitions().size())
						throw new IllegalArgumentException("HiRDB index/table cell counts differ");
		}
	}

	private static void options(AbstractPartition<?> p) {
		if (p.getHighValue() != null || p.getLowValue() != null || p.isCompression() || p.getCompressionType() != null
				|| p.getIndexTableSpaceName() != null)
			throw new IllegalArgumentException("HiRDB physical index placement cannot specify bounds or compression");
	}

	private static void area(String name) {
		if (name == null || name.isBlank())
			throw new IllegalArgumentException("HiRDB index cell requires an RD area");
	}

	static void append(Index index, AbstractSqlBuilder<?> b) {
		var p = index.getPartitioning();
		if (p == null) {
			if (index.getTableSpaceName() != null)
				b._add(" IN ").name(index.getTableSpaceName());
			return;
		}
		boolean matrix = !p.getPartitions().getFirst().getSubPartitions().isEmpty();
		b._add(" IN (");
		int n = 0;
		for (var row : p.getPartitions()) {
			b.comma(n++ > 0)._add("(");
			if (matrix) {
				int c = 0;
				for (var cell : row.getSubPartitions())
					b.comma(c++ > 0).name(cell.getTableSpaceName());
			} else
				b.name(row.getTableSpaceName());
			b._add(")");
		}
		b._add(")");
	}
}
