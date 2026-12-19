/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.sql.AbstractAlterTableFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Constraint;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DbObjectDifferenceCollection;
import com.sqlapp.data.schemas.DbObjectPropertyDifference;
import com.sqlapp.data.schemas.Difference;
import com.sqlapp.data.schemas.IdentityGenerationType;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.SchemaObjectProperties;
import com.sqlapp.data.schemas.SchemaProperties;
import com.sqlapp.data.schemas.Table;

/**
 * Postgresテーブル生成クラス
 * 
 * @author satoh
 * 
 */
public class PostgresAlterTableFactory extends AbstractAlterTableFactory<PostgresSqlBuilder> {

	/**
	 * Detaches or attaches a table that stops or starts being a partition, and
	 * stops at a partition change that no SQL is generated for, such as a changed
	 * bound, or writes a warning for it; see {@link PostgresPartitionChanges}.
	 */
	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		final Table originalTable = difference.getOriginal(Table.class);
		final Table targetTable = difference.getTarget(Table.class);
		final PostgresPartitionChanges.Resolution partitions = PostgresPartitionChanges.resolve(difference,
				PostgresPartitionChanges.find(originalTable, targetTable), getDialect(),
				getOptions().isDecorateSchemaName());
		DbObjectDifference rest = difference;
		if (partitions.handled() && originalTable != null && targetTable != null) {
			// the other changes are generated without the partition definition change
			final Table original = originalTable.clone();
			final Table target = targetTable.clone();
			PostgresPartitionChanges.keepOriginal(List.of(original), List.of(target));
			rest = PostgresAlterSchemaFactory.diff(original, target, difference);
		}
		final List<SqlOperation> result = rest == null ? new java.util.ArrayList<>() : super.createDiffSql(rest);
		result.addAll(0, partitions.first());
		result.addAll(partitions.last());
		return result;
	}

	@Override
	protected void addAddColumn(Table originalTable, Table table, DbObjectDifference diff, List<SqlOperation> result) {
		Column column = diff.getTarget(Column.class);
		PostgresSqlBuilder builder = createSqlBuilder();
		String _default = column.getDefaultValue();
		boolean notNull = column.isNotNull();
		try {
			if (column.isNotNull()) {
				column.setDefaultValue(null);
				column.setNotNull(false);
			}
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			this.addTableComment(table, builder);
			builder.add().column();
			builder.name(column);
			builder.space().definitionForAlterColumn(column);
			add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			if (notNull) {
				if (_default != null) {
					builder = createSqlBuilder();
					builder.alter().table();
					builder.name(table, this.getOptions().isDecorateSchemaName());
					builder.alter().column();
					builder.name(column);
					builder.set().default_().space()._add(_default);
					add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
					//
					builder = createSqlBuilder();
					builder.update().space().name(table, this.getOptions().isDecorateSchemaName());
					builder.lineBreak();
					builder.set().space().name(column).eq().space()._add(_default);
					builder.lineBreak();
					builder.where().space().name(column).is().null_();
					add(result, createOperation(builder.toString(), SqlType.UPDATE_TABLE, null, column));
				}
				//
				builder = createSqlBuilder();
				builder.alter().table();
				builder.name(table, this.getOptions().isDecorateSchemaName());
				builder.alter().column();
				builder.name(column);
				builder.set().not().null_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			}
		} finally {
			column.setDefaultValue(_default);
			column.setNotNull(notNull);
		}
	}

	private static final Set<String> TYPE_PROPERTIES = Set.of(SchemaProperties.DATA_TYPE.getLabel(),
			SchemaProperties.DATA_TYPE_NAME.getLabel(), SchemaProperties.LENGTH.getLabel(),
			SchemaProperties.OCTET_LENGTH.getLabel(), SchemaProperties.SCALE.getLabel(),
			SchemaProperties.ARRAY_DIMENSION.getLabel(), SchemaProperties.ARRAY_DIMENSION_LOWER_BOUND.getLabel(),
			SchemaProperties.ARRAY_DIMENSION_UPPER_BOUND.getLabel(), "domainName", "domain",
			SchemaProperties.COLLATION.getLabel());

	@Override
	protected void addAlterColumn(Table originalTable, Table table, Column oldColumn, Column column,
			DbObjectDifference diff, List<SqlOperation> result) {
		if (commentOnly(diff))
			return;
		Map<String, Difference<?>> changed = diff.getChangedProperties();
		boolean changeType = changed.keySet().stream().anyMatch(TYPE_PROPERTIES::contains);
		boolean changeNotNull = changed.containsKey(SchemaProperties.NOT_NULL.getLabel());
		boolean changeDefault = changed.containsKey(SchemaProperties.DEFAULT_VALUE.getLabel());
		boolean changeIdentity = changed.containsKey(SchemaProperties.IDENTITY.getLabel())
				|| changed.containsKey(SchemaProperties.IDENTITY_GENERATION_TYPE.getLabel());
		String _default = column.getDefaultValue();
		boolean notNull = column.isNotNull();
		if (changeType) {
			Column typeOnly = column.clone();
			typeOnly.setDefaultValue(null);
			typeOnly.setNotNull(false);
			typeOnly.setIdentity(false);
			typeOnly.setIdentityGenerationType((IdentityGenerationType) null);
			typeOnly.setCheck(null);
			typeOnly.setRemarks(null);
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			builder.alterColumn();
			builder.name(column);
			builder._add(" TYPE ").definitionForAlterColumn(typeOnly);
			add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
		}
		if (changeIdentity) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			builder.alter().column();
			builder.name(column);
			if (!oldColumn.isIdentity() && column.isIdentity()) {
				String gen = column.getIdentityGenerationType() == IdentityGenerationType.Always ? "ALWAYS"
						: "BY DEFAULT";
				builder._add(" ADD GENERATED ")._add(gen)._add(" AS IDENTITY");
				add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
			} else if (oldColumn.isIdentity() && !column.isIdentity()) {
				builder._add(" DROP IDENTITY");
				add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
			} else if (oldColumn.isIdentity() && column.isIdentity()
					&& changed.containsKey(SchemaProperties.IDENTITY_GENERATION_TYPE.getLabel())) {
				String gen = column.getIdentityGenerationType() == IdentityGenerationType.Always ? "ALWAYS"
						: "BY DEFAULT";
				builder._add(" SET GENERATED ")._add(gen);
				add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
			}
		}
		if (changeDefault) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			builder.alter().column();
			builder.name(column);
			if (_default != null) {
				builder.set().default_().space()._add(_default);
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
				if (notNull) {
					builder = createSqlBuilder();
					builder.update().space().name(table, this.getOptions().isDecorateSchemaName());
					builder.lineBreak();
					builder.set().space().name(column).eq().space()._add(_default);
					builder.lineBreak();
					builder.where().space().name(column).is().null_();
					add(result, createOperation(builder.toString(), SqlType.UPDATE_TABLE, null, column));
				}
			} else {
				builder.drop().default_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			}
		}
		if (changeNotNull) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			builder.alter().column();
			builder.name(column);
			if (notNull) {
				builder.set().not().null_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			} else {
				builder.drop().not().null_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			}
		}
	}

	private boolean commentOnly(DbObjectDifference difference) {
		return !difference.getChangedProperties().isEmpty() && difference.getChangedProperties().keySet().stream()
				.allMatch(key -> key.equals(SchemaProperties.REMARKS.getLabel()));
	}

	@Override
	protected void addIndexDefinition(Table original, Table table, Index oldIndex, Index index,
			DbObjectDifference difference, List<SqlOperation> result) {
		if (!commentOnly(difference))
			super.addIndexDefinition(original, table, oldIndex, index, difference, result);
	}

	@Override
	protected void addConstraintDefinition(Table original, Table table, Constraint oldConstraint, Constraint constraint,
			DbObjectDifference difference, List<SqlOperation> result) {
		if (!commentOnly(difference))
			super.addConstraintDefinition(original, table, oldConstraint, constraint, difference, result);
	}

	@Override
	protected void addOtherDefinitions(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			List<SqlOperation> result) {
		addPropertiesDefinitions(allDiff, originalTable, table, result);
		addCommentDefinitions(allDiff, originalTable, table, result);
	}

	protected void addPropertiesDefinitions(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			List<SqlOperation> result) {
		Difference<?> diff = allDiff.get("oids");
		if (diff != null) {
			PostgresSqlBuilder builder = this.createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			Boolean bool = Converters.getDefault().convertObject(diff.getTarget(), Boolean.class);
			if (bool != null && bool.booleanValue()) {
				builder.set().with().oids();
			} else {
				builder.set().without().oids();
			}
			addSql(result, builder, SqlType.ALTER, table);
		}
	}

	protected void addCommentDefinitions(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			List<SqlOperation> result) {
		Difference<?> tableProp = allDiff.get(SchemaProperties.REMARKS.getLabel());
		if (tableProp != null && tableProp.getState().isChanged()) {
			PostgresSqlBuilder builder = this.createSqlBuilder();
			builder.comment().on().table().space().name(table, this.getOptions().isDecorateSchemaName()).is()
					.$if(table.getRemarks() != null, () -> builder.sqlChar(table.getRemarks()), () -> builder.null_());
			addSql(result, builder, SqlType.SET_COMMENT, table);
		}
		DbObjectDifferenceCollection colsDiff = (DbObjectDifferenceCollection) allDiff
				.get(SchemaObjectProperties.COLUMNS.getLabel());
		if (colsDiff != null) {
			List<DbObjectPropertyDifference> diffs = colsDiff.findModifiedProperties(this.getDialect(),
					SchemaProperties.REMARKS.getLabel(), Column.class);
			for (DbObjectPropertyDifference diff : diffs) {
				Column obj = (Column) diff.getTargetParent();
				PostgresSqlBuilder builder = this.createSqlBuilder();
				builder.comment().on().column().space().columnName(obj, true, this.getOptions().isDecorateSchemaName())
						.is()
						.$if(obj.getRemarks() != null, () -> builder.sqlChar(obj.getRemarks()), () -> builder.null_());
				addSql(result, builder, SqlType.SET_COMMENT, obj);
			}
		}
		DbObjectDifferenceCollection indexDiff = (DbObjectDifferenceCollection) allDiff
				.get(SchemaObjectProperties.INDEXES.getLabel());
		if (indexDiff != null) {
			List<DbObjectPropertyDifference> diffs = indexDiff.findModifiedProperties(this.getDialect(),
					SchemaProperties.REMARKS.getLabel(), Index.class);
			for (DbObjectPropertyDifference diff : diffs) {
				Index obj = (Index) diff.getTargetParent();
				PostgresSqlBuilder builder = this.createSqlBuilder();
				builder.comment().on().index().space().name(obj, this.getOptions().isDecorateSchemaName()).is()
						.$if(obj.getRemarks() != null, () -> builder.sqlChar(obj.getRemarks()), () -> builder.null_());
				addSql(result, builder, SqlType.SET_COMMENT, obj);
			}
		}
		DbObjectDifferenceCollection consDiff = (DbObjectDifferenceCollection) allDiff
				.get(SchemaObjectProperties.CONSTRAINTS.getLabel());
		if (consDiff != null) {
			List<DbObjectPropertyDifference> diffs = consDiff.findModifiedProperties(this.getDialect(),
					SchemaProperties.REMARKS.getLabel(), Constraint.class);
			for (DbObjectPropertyDifference diff : diffs) {
				Constraint obj = (Constraint) diff.getTargetParent();
				PostgresSqlBuilder builder = this.createSqlBuilder();
				builder.comment().on().constraint().space().name(obj, this.getOptions().isDecorateSchemaName()).on()
						.name(table, this.getOptions().isDecorateSchemaName()).is()
						.$if(obj.getRemarks() != null, () -> builder.sqlChar(obj.getRemarks()), () -> builder.null_());
				addSql(result, builder, SqlType.SET_COMMENT, obj);
			}
		}
	}
}
