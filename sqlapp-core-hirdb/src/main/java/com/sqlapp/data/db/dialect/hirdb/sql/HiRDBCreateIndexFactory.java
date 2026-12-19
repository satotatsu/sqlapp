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
		if (!index.getSpecifics().containsKey("hirdb.PARTIAL_PATH")
				&& (index.getSpecifics().containsKey("hirdb.PARTIAL_TYPE")
						|| index.getSpecifics().containsKey("hirdb.PARTIAL_UNIQUE_TAG")))
			throw new IllegalArgumentException("Partial XML index options require hirdb.PARTIAL_PATH");
		if (index.getSpecifics().containsKey("hirdb.PARTIAL_PATH")) {
			addPartial(index, builder);
			return;
		}
		if (index.getIndexType() != null && index.getIndexType() != IndexType.BTree
				&& (index.getSpecifics().containsKey("hirdb.FREE_AREA")
						|| index.getSpecifics().containsKey("hirdb.SPLIT_OPT")))
			throw new UnsupportedOperationException(
					"HiRDB physical options are implemented only for basic B-tree indexes");
		if (index.getTable() != null
				&& index.getTable().getTableType() == com.sqlapp.data.schemas.Table.TableType.Temporary
				&& (index.getIndexType() != null && index.getIndexType() != IndexType.BTree
						|| index.getTableSpaceName() != null))
			throw new UnsupportedOperationException(
					"HiRDB temporary indexes require basic B-tree indexes without RD areas");
		String exceptValues = index.getSpecifics().get("hirdb.EXCEPT_VALUES");
		if (exceptValues != null && !"Y".equals(exceptValues) && !"N".equals(exceptValues))
			throw new IllegalArgumentException("hirdb.EXCEPT_VALUES must be Y or N");
		if ("Y".equals(exceptValues)) {
			if (index.getTable() == null)
				throw new IllegalArgumentException("HiRDB EXCEPT VALUES requires the owning table and columns");
			if (index.getIndexType() != null && index.getIndexType() != IndexType.BTree || index.getColumns().isEmpty())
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
		if (index.getIndexType() == IndexType.Xml || index.getIndexType() == IndexType.Other) {
			if (index.getTable() != null && HiRDBPhysicalSupport.fixed(index.getTable()))
				throw new UnsupportedOperationException("HiRDB plugin indexes cannot target FIX tables");
			if (getOptions().isCreateIfNotExists() || index.isUnique() || index.getWhere() != null
					|| !index.getIncludes().isEmpty() || index.getColumns().size() != 1
					|| index.getColumns().getFirst().getOrder() == com.sqlapp.data.schemas.Order.Desc)
				throw new IllegalArgumentException(
						"HiRDB IXXML requires one ascending column without UNIQUE/INCLUDE/WHERE");
			String owner = index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_OWNER",
					index.getIndexType() == IndexType.Xml ? "MASTER" : null);
			String type = index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_NAME",
					index.getIndexType() == IndexType.Xml ? "IXXML" : null);
			if (owner == null || owner.isBlank() || type == null || type.isBlank())
				throw new IllegalArgumentException(
						"Generic HiRDB plugin index requires INDEX_TYPE_OWNER and INDEX_TYPE_NAME");
			if (index.getIndexType() == IndexType.Xml && (!"MASTER".equals(owner) || !"IXXML".equals(type)))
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
		if (getOptions().isCreateIfNotExists() || index.getWhere() != null
				|| index.getIndexType() != null && index.getIndexType() != IndexType.BTree)
			throw new UnsupportedOperationException("HiRDB supports only basic B-tree indexes in this dialect");
		if (index.getColumns().isEmpty())
			throw new IllegalArgumentException("HiRDB index requires columns");
		var basic = index.clone().setIndexType((IndexType) null);
		// Keep the parent table identity when suppressing the generic USING BTREE
		// clause.
		if (index.getIndexType() == IndexType.BTree) {
			basic.setTableName(index.getTableName());
			var owner = new com.sqlapp.data.schemas.Table(index.getTableName()).setSchemaName(index.getSchemaName());
			owner.getIndexes().add(basic);
			super.addCreateObject(basic, builder);
		} else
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

	private void addPartial(Index index, AbstractSqlBuilder<?> builder) {
		String path = index.getSpecifics().get("hirdb.PARTIAL_PATH");
		String type = index.getSpecifics().get("hirdb.PARTIAL_TYPE");
		String tag = index.getSpecifics().get("hirdb.PARTIAL_UNIQUE_TAG");
		if (index.getIndexType() != IndexType.Xml || index.getColumns().size() != 1 || index.getWhere() != null
				|| !index.getIncludes().isEmpty() || getOptions().isCreateIfNotExists()
				|| index.getSpecifics().containsKey("hirdb.INDEX_TYPE_NAME")
				|| index.getSpecifics().containsKey("hirdb.INDEX_TYPE_OWNER")
				|| index.getSpecifics().containsKey("hirdb.PLUGIN_DESCRIPTION")
				|| "Y".equals(index.getSpecifics().get("hirdb.EXCEPT_VALUES")))
			throw new IllegalArgumentException(
					"Partial XML index requires one XML column without plugin identity, WHERE, INCLUDE or EXCEPT VALUES");
		if (path == null || path.isBlank() || path.indexOf(0) >= 0)
			throw new IllegalArgumentException("hirdb.PARTIAL_PATH requires a partial-structure path");
		String normalized = partialType(type);
		if (tag != null && !"Y".equals(tag) && !"N".equals(tag) || index.isUnique() && "N".equals(tag))
			throw new IllegalArgumentException("PARTIAL_UNIQUE_TAG must be Y/N and cannot be N for UNIQUE");
		if (index.getTable() != null && !index.getTable().getColumns().isEmpty()) {
			var column = index.getTable().getColumns().get(index.getColumns().getFirst().getName());
			if (column == null || column.getDataType() != com.sqlapp.data.db.datatype.DataType.SQLXML)
				throw new IllegalArgumentException("Partial XML index requires a known SQLXML column");
		}
		builder._add("CREATE ");
		if (index.isUnique())
			builder._add("UNIQUE ");
		builder._add("INDEX ").name(index, getOptions().isDecorateSchemaName())._add(" ON ")
				.name(index.getTable(), getOptions().isDecorateSchemaName())._add(" (")
				.name(index.getColumns().getFirst().getName());
		if (index.getColumns().getFirst().getOrder() == com.sqlapp.data.schemas.Order.Desc)
			builder._add(" DESC");
		builder._add(")");
		HiRDBIndexPlacementSupport.append(index, builder);
		builder._add(" KEY ");
		if ("Y".equals(tag) && !index.isUnique())
			builder._add("USING UNIQUE TAG ");
		builder._add("FROM '")._add(path.replace("'", "''"))._add("' AS ")._add(normalized);
		HiRDBPhysicalSupport.addIndexOptions(index.getSpecifics(), builder);
	}

	private static String partialType(String type) {
		if (type == null)
			throw new IllegalArgumentException("hirdb.PARTIAL_TYPE is required");
		String normalized = type.toUpperCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
		if (normalized.equals("INTEGER") || normalized.equals("FLOAT") || normalized.equals("DECIMAL"))
			return normalized;
		var decimal = java.util.regex.Pattern.compile("DECIMAL\\(([0-9]+)(?:,([0-9]+))?\\)").matcher(normalized);
		if (decimal.matches()) {
			int precision = Integer.parseInt(decimal.group(1)),
					scale = decimal.group(2) == null ? 0 : Integer.parseInt(decimal.group(2));
			if (precision >= 1 && precision <= 38 && scale <= precision)
				return normalized;
		}
		var varchar = java.util.regex.Pattern.compile("VARCHAR\\(([0-9]+)\\)").matcher(normalized);
		if (varchar.matches() && Integer.parseInt(varchar.group(1)) >= 1 && Integer.parseInt(varchar.group(1)) <= 32000)
			return normalized;
		throw new IllegalArgumentException("Partial XML key type must be INTEGER, FLOAT, DECIMAL(p,s) or VARCHAR(n)");
	}

}
