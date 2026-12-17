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

import com.sqlapp.data.db.sql.CreateIndexFactory;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.util.AbstractSqlBuilder;

/** Generates basic HiRDB B-tree indexes. */
public class HiRDBCreateIndexFactory extends CreateIndexFactory {
	/** Creates the HiRDB SQL factory. */
	public HiRDBCreateIndexFactory() {
	}

	@Override
	public java.util.List<com.sqlapp.data.db.sql.SqlOperation> createSql(Index index) {
		if (index.getTable() != null)
			return super.createSql(index);
		if (index.getTableName() == null || index.getTableName().isBlank())
			throw new IllegalArgumentException("HiRDB index creation requires its table identity");
		var copy = index.clone();
		var table = new com.sqlapp.data.schemas.Table(index.getTableName()).setSchemaName(index.getSchemaName());
		table.getIndexes().add(copy);
		return super.createSql(copy);
	}

	@Override
	public void addCreateObject(Index index, AbstractSqlBuilder<?> builder) {
		HiRDBIndexPlacementSupport.validate(index, index.getTable());

		HiRDBPhysicalSupport.validateIndex(index.getSpecifics());
		if (index.getIndexType() != null && (index.getSpecifics().containsKey("hirdb.FREE_AREA")
				|| index.getSpecifics().containsKey("hirdb.SPLIT_OPT")))
			throw new UnsupportedOperationException(
					"HiRDB physical options are implemented only for basic B-tree indexes");
		if (index.getTable() != null
				&& index.getTable().getTableType() == com.sqlapp.data.schemas.Table.TableType.Temporary
				&& (index.getIndexType() != null || index.getTableSpaceName() != null))
			throw new UnsupportedOperationException(
					"HiRDB temporary indexes require basic B-tree indexes without RD areas");
		String exceptValues = index.getSpecifics().get("hirdb.EXCEPT_VALUES");
		if (exceptValues != null && !"Y".equals(exceptValues) && !"N".equals(exceptValues))
			throw new IllegalArgumentException("hirdb.EXCEPT_VALUES must be Y or N");
		if ("Y".equals(exceptValues)) {
			if (index.getTable() == null)
				throw new IllegalArgumentException("HiRDB EXCEPT VALUES requires the owning table and columns");
			if (index.getIndexType() != null || index.getColumns().isEmpty())
				throw new UnsupportedOperationException("HiRDB EXCEPT VALUES requires a basic B-tree index");
			String count = index.getSpecifics().get("hirdb.N_EXCEPT_VALUES");
			if (count != null && !"1".equals(count))
				throw new IllegalArgumentException("HiRDB NULL exclusion requires one excluded key");
			for (var reference : index.getColumns()) {
				var column = index.getTable().getColumns().get(reference.getName());
				if (column == null || column.isNotNull() || column.getArrayDimension() > 0)
					throw new IllegalArgumentException("HiRDB EXCEPT VALUES requires known nullable scalar columns");
			}
		}
		if (index.getIndexType() == IndexType.Xml) {
			if (index.getTable() != null && HiRDBPhysicalSupport.fixed(index.getTable()))
				throw new UnsupportedOperationException("HiRDB plugin indexes cannot target FIX tables");
			if (getOptions().isCreateIfNotExists() || index.isUnique() || index.getWhere() != null
					|| !index.getIncludes().isEmpty() || index.getColumns().size() != 1
					|| index.getColumns().getFirst().getOrder() == com.sqlapp.data.schemas.Order.Desc)
				throw new IllegalArgumentException(
						"HiRDB IXXML requires one ascending column without UNIQUE/INCLUDE/WHERE");
			String owner = index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_OWNER", "MASTER");
			String type = index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_NAME", "IXXML");
			if (!"MASTER".equals(owner) || !"IXXML".equals(type))
				throw new UnsupportedOperationException("HiRDB XML index type must be MASTER.IXXML");
			if (index.getTableSpaceName() == null && index.getPartitioning() == null)
				throw new IllegalArgumentException("Set the IXXML index tableSpaceName to its LOB RD area");
			builder._add("CREATE INDEX ").name(index, getOptions().isDecorateSchemaName())._add(" USING TYPE ")
					.name(owner)._add(".").name(type)._add(" ON ")
					.name(index.getTable(), getOptions().isDecorateSchemaName())._add(" (")
					.name(index.getColumns().getFirst().getName())._add(")");
			HiRDBIndexPlacementSupport.append(index, builder);
			String options = index.getSpecifics().get("hirdb.PLUGIN_DESCRIPTION");
			if (options != null)
				builder._add(" PLUGIN '")._add(options.replace("'", "''"))._add("'");
			return;
		}
		if (getOptions().isCreateIfNotExists() || index.getWhere() != null || index.getIndexType() != null)
			throw new UnsupportedOperationException("HiRDB supports only basic B-tree indexes in this dialect");
		if (index.getColumns().isEmpty())
			throw new IllegalArgumentException("HiRDB index requires columns");
		super.addCreateObject(index, builder);
		HiRDBIndexPlacementSupport.append(index, builder);
		HiRDBPhysicalSupport.addIndexOptions(index.getSpecifics(), builder);
		if ("Y".equals(exceptValues)) {
			builder._add(" EXCEPT VALUES (");
			for (int i = 0; i < index.getColumns().size(); i++)
				builder.comma(i > 0)._add("NULL");
			builder._add(")");
		}
	}
}
