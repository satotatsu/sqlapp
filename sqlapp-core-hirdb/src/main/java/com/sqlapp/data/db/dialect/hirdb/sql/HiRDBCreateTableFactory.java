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

import java.util.List;
import com.sqlapp.data.db.sql.AbstractCreateTableFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * HiRDB basic permanent tables. Names of PRIMARY KEYs cannot be specified in
 * HiRDB.
 */
public class HiRDBCreateTableFactory extends AbstractCreateTableFactory<AbstractSqlBuilder<?>> {
	/** Creates the HiRDB SQL factory. */
	public HiRDBCreateTableFactory() {
	}

	@Override
	public List<SqlOperation> createSql(Table table) {
		HiRDBPhysicalSupport.validateTable(table);
		HiRDBPartitionSupport.validate(table);
		if (table.getTableType() != null && table.getTableType() != Table.TableType.File
				&& table.getTableType() != Table.TableType.Temporary)
			throw new UnsupportedOperationException("HiRDB specialized table DDL is not implemented");
		String commitRows = table.getSpecifics().get("hirdb.TMP_COMMIT_ROWS");
		if (commitRows != null && (table.getTableType() != Table.TableType.Temporary
				|| (!"D".equals(commitRows) && !"P".equals(commitRows))))
			throw new IllegalArgumentException("hirdb.TMP_COMMIT_ROWS requires a temporary table and D or P");
		if (table.getTableType() == Table.TableType.Temporary) {
			if (table.getTableSpaceName() != null)
				throw new UnsupportedOperationException("HiRDB temporary tables cannot specify RD areas");
			for (var constraint : table.getConstraints())
				if (!(constraint instanceof com.sqlapp.data.schemas.UniqueConstraint key) || !key.isPrimaryKey()
						|| key.getIndexType() != null || key.getSpecifics().get("hirdb.RDAREA_NAME") != null)
					throw new UnsupportedOperationException(
							"HiRDB temporary tables support only basic primary-key constraints");
			for (Index index : table.getIndexes())
				if (index.getIndexType() != null || index.getTableSpaceName() != null)
					throw new UnsupportedOperationException(
							"HiRDB temporary indexes require basic B-tree indexes without RD areas");
			for (Column column : table.getColumns())
				if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.BLOB
						|| column.getDataType() == com.sqlapp.data.db.datatype.DataType.SQLXML
						|| column.getDataType() == com.sqlapp.data.db.datatype.DataType.OTHER
						|| column.getDataType() == com.sqlapp.data.db.datatype.DataType.STRUCT
						|| column.getCheckConstraint() != null)
					throw new UnsupportedOperationException(
							"Unsupported HiRDB temporary-table column: " + column.getName());
		}
		if (getOptions().isCreateIfNotExists())
			throw new UnsupportedOperationException("HiRDB has no CREATE TABLE IF NOT EXISTS");
		if (table.getColumns().isEmpty())
			throw new IllegalArgumentException("HiRDB CREATE TABLE requires columns");
		if (!table.getConstraints().getExcludeConstraints().isEmpty())
			throw new UnsupportedOperationException("HiRDB EXCLUDE constraints are not supported");
		for (Column column : table.getColumns())
			HiRDBSqlSupport.validateColumn(column);
		long clusters = table.getIndexes().stream()
				.filter(i -> i.getIndexType() == IndexType.Clustered && !isConstraintIndex(table, i)).count()
				+ table.getConstraints().getUniqueConstraints().stream()
						.filter(k -> k.getIndexType() == IndexType.Clustered).count();
		if (clusters > 1)
			throw new IllegalArgumentException("HiRDB permits only one CLUSTER KEY per table");
		return super.createSql(table);
	}

	@Override
	protected void addCreateObject(Table table, AbstractSqlBuilder<?> builder) {
		if (table.getTableType() == Table.TableType.Temporary || HiRDBPhysicalSupport.fixed(table)) {
			builder._add("CREATE ");
			if ("S".equals(table.getSpecifics().get("hirdb.SHARED")))
				builder._add("SHARE ");
			if (HiRDBPhysicalSupport.fixed(table))
				builder._add("FIX ");
			if (table.getTableType() == Table.TableType.Temporary)
				builder._add("GLOBAL TEMPORARY ");
			builder._add("TABLE ").name(table, getOptions().isDecorateSchemaName());
		} else
			super.addCreateObject(table, builder);
	}

	@Override
	protected void addColumnDefinition(Column column, AbstractSqlBuilder<?> builder) {
		builder.name(column).space();
		HiRDBSqlSupport.addType(column, builder);
		HiRDBColumnSupport.addStorage(column, builder);
		if (column.getDefaultValue() != null)
			builder._add(" DEFAULT ")._add(column.getDefaultValue());
		if (column.isNotNull() && !"R".equals(column.getSpecifics().get("hirdb.RESERVED_COLUMN")))
			builder._add(" NOT NULL");
		HiRDBColumnSupport.addDefault(column, builder);
		if (column.getCheckConstraint() != null) {
			builder.space();
			getAddTableObjectDetailOperationFactory(column.getCheckConstraint())
					.addObjectDetail(column.getCheckConstraint(), column.getTable(), builder);
		}
		HiRDBColumnSupport.addAttributes(column, builder);
	}

	@Override
	protected void addForeignKeyConstraintDefinitions(Table table, AbstractSqlBuilder<?> builder) {
		for (ForeignKeyConstraint key : table.getConstraints().getForeignKeyConstraints())
			if (!key.isVirtual())
				addConstraintDefinition(key, builder);
	}

	@Override
	protected void addOption(Table table, AbstractSqlBuilder<?> builder) {
		HiRDBPartitionSupport.append(table, builder);
		if (table.getTableType() == Table.TableType.Temporary) {
			HiRDBPhysicalSupport.addTableOptions(table, builder);
			builder._add(" ON COMMIT ")
					._add("P".equals(table.getSpecifics().get("hirdb.TMP_COMMIT_ROWS")) ? "PRESERVE" : "DELETE")
					._add(" ROWS");
			return;
		}
		if (table.getTableSpaceName() != null)
			builder._add(" IN ").name(table.getTableSpaceName());
		HiRDBPhysicalSupport.addTableOptions(table, builder);
	}

	@Override
	protected void addCreateIndexDefinition(Table table, Index index, List<SqlOperation> result) {
		if (index.getIndexType() != IndexType.Clustered)
			result.addAll(getSqlFactoryRegistry().createSql(index, SqlType.CREATE));
	}

	@Override
	protected void addIndexDefinitions(Table table, AbstractSqlBuilder<?> builder) {
		for (Index index : table.getIndexes()) {
			if (index.getIndexType() != IndexType.Clustered || isConstraintIndex(table, index))
				continue;
			if ("Y".equals(index.getSpecifics().get("hirdb.EXCEPT_VALUES")))
				throw new UnsupportedOperationException("HiRDB cluster-key NULL exclusion is not implemented");
			HiRDBPhysicalSupport.validateIndex(index.getSpecifics());
			HiRDBIndexPlacementSupport.validate(index, table);
			if (table.getPartitioning() != null && table.getPartitioning().getSubPartitioningType() != null
					&& index.getColumns().size() < 2)
				throw new IllegalArgumentException("HiRDB matrix CLUSTER KEY requires multiple columns");
			if (index.getColumns().isEmpty() || index.getWhere() != null || !index.getIncludes().isEmpty())
				throw new IllegalArgumentException(
						"HiRDB CLUSTER KEY requires plain key columns without INCLUDE/WHERE");
			builder.lineBreak().comma()._add(index.isUnique() ? "UNIQUE CLUSTER KEY (" : "CLUSTER KEY (");
			var names = new java.util.HashSet<String>();
			for (int i = 0; i < index.getColumns().size(); i++) {
				var column = index.getColumns().get(i);
				if (!names.add(column.getName()) || !table.getColumns().contains(column.getName()))
					throw new IllegalArgumentException("Invalid HiRDB cluster column: " + column.getName());
				builder.comma(i > 0).name(column);
				if (column.getOrder() == com.sqlapp.data.schemas.Order.Desc)
					builder._add(" DESC");
			}
			builder._add(")");
			HiRDBIndexPlacementSupport.append(index, builder);
			HiRDBPhysicalSupport.addIndexOptions(index.getSpecifics(), builder);
		}
	}

	@Override
	protected void addOtherDefinitions(Table table, List<SqlOperation> result) {
		if (table.getRemarks() != null)
			result.addAll(getSqlFactoryRegistry().createSql(table, SqlType.SET_COMMENT));
		for (Column column : table.getColumns())
			if (column.getRemarks() != null)
				result.addAll(getSqlFactoryRegistry().createSql(column, SqlType.SET_COMMENT));
	}
}
