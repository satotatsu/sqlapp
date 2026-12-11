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
		if (column.getDefaultValue() != null)
			b._add(" DEFAULT ")._add(column.getDefaultValue());
		if (column.isNotNull())
			b._add(" NOT NULL");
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
			if (!Set.of("name", "remarks", "length", "defaultValue").contains(property))
				throw new UnsupportedOperationException("HiRDB column change is not implemented: " + property);
		if (!changed.containsKey("length") && !changed.containsKey("defaultValue"))
			return;
		HiRDBSqlSupport.validateColumn(column);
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
		if (changed.containsKey("defaultValue")) {
			if (column.getDefaultValue() == null)
				b._add(" DROP DEFAULT");
			else
				b._add(" SET DEFAULT ")._add(column.getDefaultValue());
		}
		add(result, createOperation(b.toString(), SqlType.ALTER, oldColumn, column));
	}

	@Override
	protected void addCreateIndexDefinition(Table original, Table target, Index index, List<SqlOperation> result) {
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
