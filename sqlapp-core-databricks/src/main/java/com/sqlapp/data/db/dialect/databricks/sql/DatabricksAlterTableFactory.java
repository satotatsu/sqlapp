/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.*;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;

/**
 * Delta ALTER operations; feature prerequisites are never enabled implicitly.
 */
public class DatabricksAlterTableFactory extends AbstractAlterTableFactory<DatabricksSqlBuilder> {
	@Override
	protected void addRenameTable(Table old, Table table, List<SqlOperation> result) {
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(old, true)._add(" RENAME TO ").name(table, true);
		add(result, createOperation(b.toString(), SqlType.ALTER, old, table));
	}

	@Override
	protected void addAddColumn(Table old, Table table, DbObjectDifference diff, List<SqlOperation> result) {
		Column c = diff.getTarget(Column.class);
		if (c.isIdentity() || c.getFormula() != null)
			throw new UnsupportedOperationException(
					"Databricks cannot add identity/generated columns through automatic ALTER");
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" ADD COLUMN ").name(c).space().definition(c, true);
		add(result, createOperation(b.toString(), SqlType.ALTER, c));
	}

	@Override
	protected void addAlterColumn(Table old, Table table, Column before, Column c, DbObjectDifference diff,
			List<SqlOperation> result) {
		if (before.isIdentity() != c.isIdentity() || !Objects.equals(before.getFormula(), c.getFormula())
				|| !Objects.equals(before.getIdentityStartValue(), c.getIdentityStartValue())
				|| !Objects.equals(before.getIdentityStep(), c.getIdentityStep())
				|| !Objects.equals(before.getIdentityGenerationType(), c.getIdentityGenerationType()))
			throw new UnsupportedOperationException(
					"Identity/generated column changes require explicit Databricks DDL");
		if (!Objects.equals(before.getCollation(), c.getCollation())
				|| !Objects.equals(before.getCharacterSet(), c.getCharacterSet())
				|| !Objects.equals(before.getCheck(), c.getCheck())
				|| !Objects.equals(before.getOnUpdate(), c.getOnUpdate()))
			throw new UnsupportedOperationException("Unsupported Databricks column option change");
		String a = createSqlBuilder().addTypeDefinition(before).toString(),
				z = createSqlBuilder().addTypeDefinition(c).toString();
		if (!a.equals(z))
			add(result, alter(table, before, "TYPE " + z, c));
		if (before.isNotNull() != c.isNotNull())
			add(result, alter(table, before, c.isNotNull() ? "SET NOT NULL" : "DROP NOT NULL", c));
		if (!Objects.equals(before.getDefaultValue(), c.getDefaultValue()))
			add(result, alter(table, before,
					c.getDefaultValue() == null ? "DROP DEFAULT" : "SET DEFAULT " + c.getDefaultValue(), c));
		if (!Objects.equals(before.getRemarks(), c.getRemarks()))
			add(result, alter(table, before,
					"COMMENT " + getDialect().toStringLiteral(c.getRemarks() == null ? "" : c.getRemarks()), c));
	}

	@Override
	protected void addRenameColumn(Table old, Table table, Column before, Column c, DbObjectDifference diff,
			List<SqlOperation> result) {
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" RENAME COLUMN ").name(before)._add(" TO ").name(c);
		add(result, createOperation(b.toString(), SqlType.ALTER, before, c));
	}

	private SqlOperation alter(Table table, Column before, String action, Column target) {
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" ALTER COLUMN ").name(before).space()._add(action);
		return createOperation(b.toString(), SqlType.ALTER, before, target);
	}

	@Override
	protected void addCreateConstraintDefinition(Table old, Table table, Constraint before, Constraint c,
			DbObjectDifference diff, List<SqlOperation> result) {
		if (c instanceof ForeignKeyConstraint f && f.isVirtual())
			return;
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" ADD ");
		DatabricksConstraintSql.definition(c, b);
		add(result, createOperation(b.toString(), SqlType.ALTER, c));
	}

	@Override
	protected void addOtherDefinitions(Map<String, Difference<?>> diff, Table old, Table table,
			List<SqlOperation> result) {
		for (String key : diff.keySet())
			if (!Set.of("name", "columns", "constraints", "remarks", "specifics", "definition", "statement",
					"catalogName", "schemaName", "indexes", "partitioning").contains(key))
				throw new UnsupportedOperationException("Unsupported Databricks table change: " + key);
		if (!Objects.equals(old.getRemarks(), table.getRemarks())) {
			var b = createSqlBuilder();
			b._add("COMMENT ON TABLE ").name(table, true)._add(" IS ")
					.sqlChar(table.getRemarks() == null ? "" : table.getRemarks());
			add(result, createOperation(b.toString(), SqlType.SET_COMMENT, table));
		}
		if (!old.getSpecifics().equals(table.getSpecifics())
				|| !Objects.equals(old.getDefinition(), table.getDefinition())
				|| !Objects.equals(old.getStatement(), table.getStatement())
				|| !Objects.equals(old.getCatalogName(), table.getCatalogName())
				|| !Objects.equals(old.getSchemaName(), table.getSchemaName()))
			throw new UnsupportedOperationException(
					"Native DDL, storage or namespace changes require explicit Databricks SQL");
	}

	@Override
	protected void addCreateIndexDefinition(Table old, Table table, Index before, Index index, DbObjectDifference diff,
			List<SqlOperation> result) {
		throw new UnsupportedOperationException("Databricks has no ordinary relational indexes");
	}

	@Override
	protected void addDropIndexDefinition(Table old, Table table, Index before, Index index, DbObjectDifference diff,
			List<SqlOperation> result) {
		throw new UnsupportedOperationException("Databricks has no ordinary relational indexes");
	}

	@Override
	protected void addPartitionDefinition(Map<String, Difference<?>> diff, Table old, Table table,
			DbObjectDifference partition, List<SqlOperation> result) {
		throw new UnsupportedOperationException("Partition changes require explicit Databricks DDL");
	}

}
