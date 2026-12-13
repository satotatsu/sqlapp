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
import com.sqlapp.data.schemas.*;
import com.sqlapp.util.AbstractSqlBuilder;

final class HiRDBPartitionSupport {
	private HiRDBPartitionSupport() {
	}

	static void validate(Table table) {
		var layout = table.getPartitioning();
		if (layout == null) {
			if (table.getSpecifics().containsKey("hirdb.DCOLUMN_NAME"))
				throw new UnsupportedOperationException("HiRDB partition metadata is incomplete");
			return;
		}
		if (!table.getConstraints().getUniqueConstraints().isEmpty())
			throw new UnsupportedOperationException("HiRDB partitioned-index layouts are not implemented");
		if (table.getTableType() == Table.TableType.Temporary || table.getSpecifics().containsKey("hirdb.SHARED")
				|| table.getTableSpaceName() != null
				|| (layout.getPartitioningType() != PartitioningType.Range
						&& layout.getPartitioningType() != PartitioningType.Hash)
				|| layout.getPartitioningColumns().size() != 1 || layout.getExpression() != null
				|| layout.getSubPartitioningType() != null || !layout.getSubPartitioningColumns().isEmpty()
				|| layout.getSubPartitionSize() != null || layout.getPartitionScheme() != null
				|| layout.getPartitions().size() < 2 || layout.getPartitions().size() > 4096)
			throw new UnsupportedOperationException(
					"HiRDB supports single-column permanent RANGE partitioning in this factory");
		var column = table.getColumns().get(layout.getPartitioningColumns().getFirst().getName());
		if (column == null || !column.isNotNull() || column.getArrayDimension() != 0 || !java.util.Set
				.of(com.sqlapp.data.db.datatype.DataType.INT, com.sqlapp.data.db.datatype.DataType.SMALLINT,
						com.sqlapp.data.db.datatype.DataType.DECIMAL, com.sqlapp.data.db.datatype.DataType.NUMERIC)
				.contains(column.getDataType()))
			throw new IllegalArgumentException("HiRDB partition key requires a known NOT NULL scalar column");
		boolean hash = layout.getPartitioningType() == PartitioningType.Hash;
		if (hash && !"HASH1".equals(table.getSpecifics().getOrDefault("hirdb.HASH_NAME", "HASH1")))
			throw new UnsupportedOperationException("HiRDB HASH generation currently supports HASH1");
		String previousArea = null;
		BigDecimal previous = null;
		for (int i = 0; i < layout.getPartitions().size(); i++) {
			var part = layout.getPartitions().get(i);
			if (part.getTableSpaceName() == null || (!hash && part.getTableSpaceName().equals(previousArea))
					|| !part.getSubPartitions().isEmpty() || part.getLowValue() != null || part.isCompression()
					|| part.getCompressionType() != null || part.getIndexTableSpaceName() != null)
				throw new IllegalArgumentException(
						"HiRDB range partitions require distinct adjacent RD areas and no explicit lower bound");
			previousArea = part.getTableSpaceName();
			if (hash) {
				if (part.getHighValue() != null)
					throw new IllegalArgumentException("HiRDB hash partitions have no bounds");
			} else if (i == layout.getPartitions().size() - 1) {
				if (!"MAXVALUE".equals(part.getHighValue()))
					throw new IllegalArgumentException("Final HiRDB range partition requires MAXVALUE");
			} else {
				if (!part.isHighValueInclusive() || part.getHighValue() == null
						|| !part.getHighValue().matches("[+-]?[0-9]+(?:\\.[0-9]+)?"))
					throw new UnsupportedOperationException(
							"HiRDB range boundaries currently require inclusive numeric literals");
				var boundary = new BigDecimal(part.getHighValue());
				var kind = column.getDataType();
				if (kind == com.sqlapp.data.db.datatype.DataType.INT
						|| kind == com.sqlapp.data.db.datatype.DataType.SMALLINT) {
					long number;
					try {
						number = boundary.longValueExact();
					} catch (ArithmeticException ex) {
						throw new IllegalArgumentException("HiRDB integer boundary must be exact", ex);
					}
					long min = kind == com.sqlapp.data.db.datatype.DataType.INT ? Integer.MIN_VALUE : Short.MIN_VALUE,
							max = kind == com.sqlapp.data.db.datatype.DataType.INT ? Integer.MAX_VALUE
									: Short.MAX_VALUE;
					if (number < min || number > max)
						throw new IllegalArgumentException("HiRDB partition boundary exceeds key range");
				} else {
					try {
						var exact = boundary.setScale(column.getScale() == null ? 0 : column.getScale(),
								java.math.RoundingMode.UNNECESSARY);
						if (column.getLength() != null && exact.precision() > column.getLength())
							throw new IllegalArgumentException("HiRDB decimal boundary exceeds key precision");
					} catch (ArithmeticException ex) {
						throw new IllegalArgumentException("HiRDB decimal boundary must be exact", ex);
					}
				}
				if (previous != null && previous.compareTo(boundary) >= 0)
					throw new IllegalArgumentException("HiRDB boundaries must increase strictly");
				previous = boundary;
			}
		}
		for (var columnValue : table.getColumns())
			if (columnValue.getDataType() == com.sqlapp.data.db.datatype.DataType.BLOB)
				throw new UnsupportedOperationException("Partitioned HiRDB LOB placement is not implemented");
	}

	static void append(Table table, AbstractSqlBuilder<?> builder) {
		var layout = table.getPartitioning();
		if (layout == null)
			return;
		boolean hash = layout.getPartitioningType() == PartitioningType.Hash;
		builder._add(hash ? " HASH HASH1 BY " : " PARTITIONED BY ")
				.name(layout.getPartitioningColumns().getFirst().getName())._add(" IN (");
		for (int i = 0; i < layout.getPartitions().size(); i++) {
			var part = layout.getPartitions().get(i);
			builder.comma(i > 0);
			if (!hash)
				builder._add("(");
			builder.name(part.getTableSpaceName());
			if (!hash)
				builder._add(")");
			if (!hash && i < layout.getPartitions().size() - 1)
				builder.space()._add(part.getHighValue());
		}
		builder._add(")");
	}
}
