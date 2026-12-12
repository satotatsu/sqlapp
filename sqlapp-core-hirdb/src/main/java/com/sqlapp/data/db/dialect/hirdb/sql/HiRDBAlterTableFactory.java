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
import java.util.Map;
import java.util.Set;
import com.sqlapp.data.db.sql.AbstractAlterTableFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * Uses the shared diff planner, with HiRDB CHANGE/RENAME and strict rejection
 * of unhandled differences.
 */
public class HiRDBAlterTableFactory extends AbstractAlterTableFactory<AbstractSqlBuilder<?>> {
	/** Creates the factory. */
	public HiRDBAlterTableFactory() {
	}

	@Override
	public List<SqlOperation> createSql(Table table) {
		throw new UnsupportedOperationException("HiRDB ALTER TABLE requires an original/target difference");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		if ((difference.getOriginal() instanceof Table originalFixed && HiRDBPhysicalSupport.fixed(originalFixed))
				|| (difference.getTarget() instanceof Table targetFixed && HiRDBPhysicalSupport.fixed(targetFixed)))
			throw new UnsupportedOperationException("HiRDB FIX-table ALTER is not implemented");
		if ((difference.getOriginal() instanceof Table original && original.getTableType() == Table.TableType.Temporary)
				|| (difference.getTarget() instanceof Table target
						&& target.getTableType() == Table.TableType.Temporary))
			throw new UnsupportedOperationException("HiRDB temporary-table ALTER is not implemented");
		for (String property : difference.toDifference().getChangedProperties(getDialect()).keySet())
			if (!Set.of("name", "remarks", "columns", "indexes", "constraints").contains(property))
				throw new UnsupportedOperationException("HiRDB table change is not implemented: " + property);
		return super.createDiffSql(difference);
	}

	@Override
	protected void addRenameTable(Table original, Table target, List<SqlOperation> result) {
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(original, getOptions().isDecorateSchemaName())._add(" RENAME TABLE TO ")
				.name(target.getName());
		add(result, createOperation(b.toString(), SqlType.ALTER, original, target));
	}

	@Override
	protected void addRenameColumn(Table original, Table target, Column oldColumn, Column column,
			DbObjectDifference diff, List<SqlOperation> result) {
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(target, getOptions().isDecorateSchemaName())._add(" RENAME COLUMN FROM ")
				.name(oldColumn.getName())._add(" TO ").name(column.getName());
		add(result, createOperation(b.toString(), SqlType.ALTER, oldColumn, column));
	}

	@Override
	protected void addAddColumn(Table original, Table target, DbObjectDifference diff, List<SqlOperation> result) {
		Column column = diff.getTarget(Column.class);
		HiRDBSqlSupport.validateColumn(column);
		if (column.getCheckConstraint() != null)
			throw new UnsupportedOperationException("HiRDB ADD column cannot add a CHECK constraint");
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(target, getOptions().isDecorateSchemaName())._add(" ADD ").name(column.getName())
				.space();
		HiRDBSqlSupport.addType(column, b);
		HiRDBColumnSupport.addStorage(column, b);
		if (column.getDefaultValue() != null)
			b._add(" DEFAULT ")._add(column.getDefaultValue());
		if (column.isNotNull())
			b._add(" NOT NULL");
		HiRDBColumnSupport.addDefault(column, b);
		add(result, createOperation(b.toString(), SqlType.ALTER, null, column));
	}

	@Override
	protected void addDeleteColumn(Table original, Table target, DbObjectDifference diff, List<SqlOperation> result) {
		Column column = diff.getOriginal(Column.class);
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(target, getOptions().isDecorateSchemaName())._add(" DROP ").name(column.getName());
		add(result, createOperation(b.toString(), SqlType.ALTER, column));
	}

	@Override
	protected void addAlterColumn(Table original, Table target, Column oldColumn, Column column,
			DbObjectDifference diff, List<SqlOperation> result) {
		var changed = diff.toDifference().getChangedProperties(getDialect());
		for (String property : changed.keySet())
			if (!Set.of("name", "remarks", "length", "defaultValue", "arrayDimensionUpperBound").contains(property))
				throw new UnsupportedOperationException("HiRDB column change is not implemented: " + property);
		if (!changed.containsKey("length") && !changed.containsKey("defaultValue")
				&& !changed.containsKey("arrayDimensionUpperBound"))
			return;
		HiRDBSqlSupport.validateColumn(column);
		if (changed.containsKey("arrayDimensionUpperBound")
				&& (oldColumn.getArrayDimension() != 1 || column.getArrayDimension() != 1
						|| column.getArrayDimensionUpperBound() < oldColumn.getArrayDimensionUpperBound()))
			throw new UnsupportedOperationException(
					"HiRDB ALTER can only widen an existing array's maximum element count");
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(target, getOptions().isDecorateSchemaName())._add(" CHANGE ")
				.name(column.getName());
		if (changed.containsKey("length")) {
			var type = column.getDataType();
			if (!Set.of(com.sqlapp.data.db.datatype.DataType.VARCHAR, com.sqlapp.data.db.datatype.DataType.NVARCHAR,
					com.sqlapp.data.db.datatype.DataType.CHAR, com.sqlapp.data.db.datatype.DataType.VARBINARY,
					com.sqlapp.data.db.datatype.DataType.BINARY).contains(type)
					|| type == com.sqlapp.data.db.datatype.DataType.CHAR && !"MCHAR".equals(column.getDataTypeName())
					|| oldColumn.getLength() == null || column.getLength() == null
					|| column.getLength() < oldColumn.getLength())
				throw new UnsupportedOperationException(
						"HiRDB ALTER only widens VARCHAR/NVARCHAR/MCHAR/MVARCHAR/BINARY columns");
			b.space();
			HiRDBSqlSupport.addType(column, b);
		}
		if (changed.containsKey("arrayDimensionUpperBound") && !changed.containsKey("length"))
			b._add(" ARRAY[")._add(Integer.toString(column.getArrayDimensionUpperBound()))._add("]");
		if (changed.containsKey("defaultValue")) {
			if (column.getDefaultValue() == null)
				b._add(" DROP DEFAULT");
			else
				b._add(" SET DEFAULT ")._add(column.getDefaultValue());
		}
		add(result, createOperation(b.toString(), SqlType.ALTER, oldColumn, column));
	}

	@Override
	protected void addIndexDefinition(Table original, Table target, Index oldIndex, Index index,
			DbObjectDifference diff, List<SqlOperation> result) {
		if (oldIndex != null && index != null
				&& (oldIndex.getIndexType() == IndexType.Clustered || index.getIndexType() == IndexType.Clustered)) {
			if (oldIndex.getIndexType() != IndexType.Clustered || index.getIndexType() != IndexType.Clustered)
				throw new UnsupportedOperationException("HiRDB cannot convert a regular index to/from CLUSTER KEY");
			var changes = diff.toDifference().getChangedProperties(getDialect()).keySet();
			if (changes.stream().anyMatch(p -> !p.equals("unique")))
				throw new UnsupportedOperationException(
						"HiRDB CLUSTER KEY ALTER only changes uniqueness on an empty table: " + changes);
			if (oldIndex.isUnique() != index.isUnique()) {
				var builder = createSqlBuilder();
				builder._add("ALTER TABLE ").name(target, getOptions().isDecorateSchemaName())
						._add(index.isUnique() ? " CHANGE CLUSTER KEY UNIQUE" : " CHANGE CLUSTER KEY");
				add(result, createOperation(builder.toString(), SqlType.ALTER, oldIndex, index));
			}
			return;
		}
		super.addIndexDefinition(original, target, oldIndex, index, diff, result);
	}

	@Override
	protected void addDropIndexDefinition(Table original, Table target, Index oldIndex, Index index,
			DbObjectDifference diff, List<SqlOperation> result) {
		result.addAll(getSqlFactoryRegistry().createSql(oldIndex, SqlType.DROP));
	}

	@Override
	protected void addCreateIndexDefinition(Table original, Table target, Index oldIndex, Index index,
			DbObjectDifference diff, List<SqlOperation> result) {
		result.addAll(getSqlFactoryRegistry().createSql(index, SqlType.CREATE));
	}

	@Override
	protected void addCreateConstraintDefinition(Table original, Table target, Constraint oldConstraint,
			Constraint constraint, DbObjectDifference diff, List<SqlOperation> result) {
		result.addAll(getSqlFactoryRegistry().createSql(constraint, SqlType.CREATE));
	}

	@Override
	protected void addDropConstraintDefinition(Table original, Table target, Constraint oldConstraint,
			Constraint constraint, DbObjectDifference diff, List<SqlOperation> result) {
		Table owner = original.clone();
		owner.setName(target.getName());
		Constraint drop = owner.getConstraints().get(original.getConstraints().indexOf(oldConstraint));
		result.addAll(getSqlFactoryRegistry().createSql(drop, SqlType.DROP));
	}

	@Override
	protected void addOtherDefinitions(Map<String, Difference<?>> diff, Table original, Table target,
			List<SqlOperation> result) {
		if (!java.util.Objects.equals(original.getRemarks(), target.getRemarks()))
			result.addAll(getSqlFactoryRegistry().createSql(target, SqlType.SET_COMMENT));
		for (Column column : target.getColumns()) {
			Column oldColumn = original.getColumns().get(column.getName());
			if (oldColumn == null || !java.util.Objects.equals(oldColumn.getRemarks(), column.getRemarks())) {
				if (oldColumn != null || column.getRemarks() != null)
					result.addAll(getSqlFactoryRegistry().createSql(column, SqlType.SET_COMMENT));
			}
		}
	}
}
