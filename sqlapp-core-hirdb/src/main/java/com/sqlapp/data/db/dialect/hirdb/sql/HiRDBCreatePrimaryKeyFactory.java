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

import java.util.HashSet;
import com.sqlapp.data.db.sql.CreateUniqueConstraintFactory;
import com.sqlapp.data.schemas.Order;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * Unnamed PRIMARY KEY, shared by CREATE TABLE and ALTER TABLE ADD PRIMARY KEY.
 */
public class HiRDBCreatePrimaryKeyFactory extends CreateUniqueConstraintFactory {
	/** Creates the HiRDB primary-key factory. */
	public HiRDBCreatePrimaryKeyFactory() {
	}

	@Override
	public void addCreateObject(UniqueConstraint key, AbstractSqlBuilder<?> builder) {
		if (key.getIndexType() == IndexType.Clustered)
			throw new UnsupportedOperationException("HiRDB PRIMARY CLUSTER KEY must be defined inside CREATE TABLE");
		if (key.getTable() == null)
			throw new IllegalArgumentException("HiRDB ADD PRIMARY KEY requires an owning table");
		if (key.getTable().getTableType() == Table.TableType.Temporary)
			throw new UnsupportedOperationException("HiRDB temporary primary keys must be defined inside CREATE TABLE");
		super.addCreateObject(key, builder);
	}

	@Override
	public void addObjectDetail(UniqueConstraint key, Table table, AbstractSqlBuilder<?> builder) {
		HiRDBConstraintSupport.validate(key);
		HiRDBPhysicalSupport.validateIndex(key.getSpecifics());
		if (!key.isPrimaryKey())
			throw new UnsupportedOperationException("Use a unique Index for HiRDB uniqueness");
		if (table == null || key.getColumns().isEmpty())
			throw new IllegalArgumentException("HiRDB PRIMARY KEY requires an owning table and columns");
		if (key.getIndexType() != null && key.getIndexType() != IndexType.Clustered || !key.getIncludes().isEmpty())
			throw new UnsupportedOperationException("HiRDB primary-key index options are not implemented");
		var names = new HashSet<String>();
		builder.space()._add(key.getIndexType() == IndexType.Clustered ? "PRIMARY CLUSTER KEY (" : "PRIMARY KEY (");
		for (int i = 0; i < key.getColumns().size(); i++) {
			var column = key.getColumns().get(i);
			if (!names.add(column.getName()) || !table.getColumns().contains(column.getName()))
				throw new IllegalArgumentException("Invalid HiRDB primary-key column: " + column.getName());
			builder.comma(i > 0).name(column);
			if (column.getOrder() == Order.Desc)
				builder._add(" DESC");
		}
		builder._add(")");
		var areas = HiRDBPlacementSupport.areas(key.getSpecifics(), "hirdb.RDAREA_PARTITION.");
		boolean divided = table.getPartitioning() != null;
		if (divided && table.getPartitioning().getPartitioningType() == com.sqlapp.data.schemas.PartitioningType.Hash
				&& !"Y".equals(table.getSpecifics().get("hirdb.FIX_HASH")))
			throw new UnsupportedOperationException("HiRDB PRIMARY KEY requires FIX HASH rather than flexible HASH");
		if (divided && table.getPartitioning().getSubPartitioningType() == com.sqlapp.data.schemas.PartitioningType.Hash
				&& !"Y".equals(table.getSpecifics().get("hirdb.SUB_FIX_HASH")))
			throw new UnsupportedOperationException(
					"HiRDB matrix PRIMARY KEY requires FIX HASH for the hash dimension");
		if (divided && (areas.size() != HiRDBPlacementSupport.count(table)
				|| key.getIndexType() != null && key.getIndexType() != IndexType.Clustered))
			throw new IllegalArgumentException(
					"HiRDB divided primary key requires one explicit B-tree RD area per table partition");
		if (divided && table.getPartitioning().getSubPartitioningType() != null
				&& key.getIndexType() == IndexType.Clustered && key.getColumns().size() < 2)
			throw new IllegalArgumentException("HiRDB matrix PRIMARY CLUSTER KEY requires multiple columns");
		if (!divided && !areas.isEmpty())
			throw new IllegalArgumentException("HiRDB divided primary key requires a partitioned table");
		String area = key.getSpecifics().get("hirdb.RDAREA_NAME");
		if (!areas.isEmpty() && area != null)
			throw new IllegalArgumentException("Conflicting HiRDB primary-key placement");
		if (!areas.isEmpty())
			HiRDBPlacementSupport.append(areas, table, builder);
		if (area != null)
			builder._add(" IN ").name(area);
		HiRDBPhysicalSupport.addIndexOptions(key.getSpecifics(), builder);
	}
}
