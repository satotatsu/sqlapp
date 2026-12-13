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
	public void addCreateObject(Index index, AbstractSqlBuilder<?> builder) {
		var layout = index.getPartitioning();
		boolean divided = index.getTable() != null && index.getTable().getPartitioning() != null;
		if (divided && layout == null)
			throw new IllegalArgumentException("HiRDB divided index requires explicit partition RD areas");
		if (layout != null) {
			if (index.getIndexType() != null || index.getTableSpaceName() != null
					|| layout.getPartitioningType() != null || !layout.getPartitioningColumns().isEmpty()
					|| layout.getExpression() != null || layout.getSubPartitioningType() != null
					|| !layout.getSubPartitioningColumns().isEmpty() || layout.getPartitionScheme() != null
					|| layout.getPartitions().size() < 2)
				throw new UnsupportedOperationException(
						"HiRDB divided B-tree index layout must contain only ordered RD areas");
			if (divided && layout.getPartitions().size() != index.getTable().getPartitioning().getPartitions().size())
				throw new IllegalArgumentException("HiRDB index/table partition counts differ");
			for (var part : layout.getPartitions())
				if (part.getTableSpaceName() == null || part.getTableSpaceName().isBlank()
						|| part.getHighValue() != null || part.getLowValue() != null
						|| !part.getSubPartitions().isEmpty() || part.isCompression()
						|| part.getCompressionType() != null || part.getIndexTableSpaceName() != null)
					throw new IllegalArgumentException("HiRDB index partition requires only an RD area");
		}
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
			if (getOptions().isCreateIfNotExists() || index.isUnique() || index.getWhere() != null
					|| !index.getIncludes().isEmpty() || index.getColumns().size() != 1
					|| index.getColumns().getFirst().getOrder() == com.sqlapp.data.schemas.Order.Desc)
				throw new IllegalArgumentException(
						"HiRDB IXXML requires one ascending column without UNIQUE/INCLUDE/WHERE");
			String owner = index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_OWNER", "MASTER");
			String type = index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_NAME", "IXXML");
			if (!"MASTER".equals(owner) || !"IXXML".equals(type))
				throw new UnsupportedOperationException("HiRDB XML index type must be MASTER.IXXML");
			if (index.getTableSpaceName() == null)
				throw new IllegalArgumentException("Set the IXXML index tableSpaceName to its LOB RD area");
			builder._add("CREATE INDEX ").name(index, getOptions().isDecorateSchemaName())._add(" USING TYPE ")
					.name(owner)._add(".").name(type)._add(" ON ")
					.name(index.getTable(), getOptions().isDecorateSchemaName())._add(" (")
					.name(index.getColumns().getFirst().getName())._add(") IN ").name(index.getTableSpaceName());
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
		if (index.getTableSpaceName() != null)
			builder._add(" IN ").name(index.getTableSpaceName());
		if (layout != null) {
			builder._add(" IN (");
			int ordinal = 0;
			for (var part : layout.getPartitions())
				builder.comma(ordinal++ > 0)._add("(").name(part.getTableSpaceName())._add(")");
			builder._add(")");
		}
		HiRDBPhysicalSupport.addIndexOptions(index.getSpecifics(), builder);
		if ("Y".equals(exceptValues)) {
			builder._add(" EXCEPT VALUES (");
			for (int i = 0; i < index.getColumns().size(); i++)
				builder.comma(i > 0)._add("NULL");
			builder._add(")");
		}
	}
}
