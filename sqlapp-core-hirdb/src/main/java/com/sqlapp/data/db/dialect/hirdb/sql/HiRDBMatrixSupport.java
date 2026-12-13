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

/**
 * Numeric two-dimensional range layouts (requires Advanced High Availability).
 */
final class HiRDBMatrixSupport {
	private HiRDBMatrixSupport() {
	}

	static void validate(Table table) {
		var p = table.getPartitioning();
		if (p.getPartitioningType() != PartitioningType.Range || p.getSubPartitioningType() != PartitioningType.Range
				|| p.getPartitioningColumns().size() != 1 || p.getSubPartitioningColumns().size() != 1
				|| p.getExpression() != null || p.getPartitionScheme() != null || p.getSubPartitionSize() != null
				|| table.getTableSpaceName() != null || table.getTableType() == Table.TableType.Temporary
				|| table.getSpecifics().containsKey("hirdb.SHARED"))
			throw new UnsupportedOperationException("HiRDB matrix supports two numeric RANGE dimensions");
		if (p.getPartitioningColumns().getFirst().getName().equals(p.getSubPartitioningColumns().getFirst().getName()))
			throw new IllegalArgumentException("HiRDB matrix keys must differ");
		if (p.getPartitions().size() < 2)
			throw new IllegalArgumentException("HiRDB matrix requires at least two rows");
		var first = p.getPartitions().getFirst();
		if (first.getSubPartitions().size() < 2
				|| (long) p.getPartitions().size() * first.getSubPartitions().size() > 4096)
			throw new IllegalArgumentException("Invalid HiRDB matrix size");
		var areas = new HashSet<String>();
		for (var row : p.getPartitions()) {
			if (row.getTableSpaceName() != null || row.getSubPartitions().size() != first.getSubPartitions().size())
				throw new IllegalArgumentException("HiRDB matrix rows must have uniform columns and no parent RD area");
			for (int n = 0; n < row.getSubPartitions().size(); n++) {
				var cell = row.getSubPartitions().get(n);
				var expected = first.getSubPartitions().get(n);
				if (!Objects.equals(cell.getHighValue(), expected.getHighValue())
						|| cell.isHighValueInclusive() != expected.isHighValueInclusive()
						|| cell.getTableSpaceName() == null || cell.getTableSpaceName().isBlank()
						|| !areas.add(cell.getTableSpaceName()))
					throw new IllegalArgumentException(
							"HiRDB matrix bounds must match across rows and RD areas must be distinct");
			}
			axis(table, p.getSubPartitioningColumns().getFirst().getName(), row.getSubPartitions());
		}
		axis(table, p.getPartitioningColumns().getFirst().getName(), p.getPartitions());
		if (!table.getIndexes().isEmpty() || !table.getConstraints().getUniqueConstraints().isEmpty() || table
				.getColumns().stream().anyMatch(c -> c.getDataType() == com.sqlapp.data.db.datatype.DataType.BLOB
						|| c.getSpecifics().keySet().stream().anyMatch(k -> k.startsWith("hirdb.LOB_ATTRIBUTE."))))
			throw new UnsupportedOperationException("HiRDB matrix indexes and LOB placement are not modeled yet");
	}

	private static void axis(Table table, String name,
			java.util.Collection<? extends AbstractPartition<?>> partitions) {
		var column = table.getColumns().get(name);
		if (column == null)
			throw new IllegalArgumentException("Missing HiRDB matrix column: " + name);
		var sample = new Table("MATRIX_AXIS");
		sample.getColumns().add(column.clone());
		var layout = new Partitioning(PartitioningType.Range);
		layout.getPartitioningColumns().add(name);
		sample.setPartitioning(layout);
		int n = 0;
		for (var part : partitions) {
			if (part.getLowValue() != null || part.isCompression() || part.getCompressionType() != null
					|| part.getIndexTableSpaceName() != null)
				throw new IllegalArgumentException("Unsupported HiRDB matrix partition options");
			layout.getPartitions().add(new Partition("P" + n).setTableSpaceName("AREA" + (n++))
					.setHighValue(part.getHighValue()).setHighValueInclusive(part.isHighValueInclusive()));
		}
		HiRDBPartitionSupport.validate(sample);
	}

	static void append(Table table, AbstractSqlBuilder<?> b) {
		var p = table.getPartitioning();
		b._add(" PARTITIONED BY MULTIDIM (").name(p.getPartitioningColumns().getFirst().getName());
		bounds(p.getPartitions(), b);
		b._add(",").name(p.getSubPartitioningColumns().getFirst().getName());
		bounds(p.getPartitions().getFirst().getSubPartitions(), b);
		b._add(") IN (");
		int r = 0;
		for (var row : p.getPartitions()) {
			b.comma(r++ > 0)._add("(");
			int c = 0;
			for (var cell : row.getSubPartitions())
				b.comma(c++ > 0).name(cell.getTableSpaceName());
			b._add(")");
		}
		b._add(")");
	}

	private static void bounds(java.util.List<? extends AbstractPartition<?>> parts, AbstractSqlBuilder<?> b) {
		b._add("(");
		for (int n = 0; n < parts.size() - 1; n++)
			b.comma(n > 0)._add("(")._add(parts.get(n).getHighValue())._add(")");
		b._add(")");
	}
}
