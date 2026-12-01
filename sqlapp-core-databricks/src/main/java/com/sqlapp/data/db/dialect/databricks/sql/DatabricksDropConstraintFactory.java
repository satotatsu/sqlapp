/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;

/** Drops only the named constraint on its owning table. */
public class DatabricksDropConstraintFactory extends AbstractSqlFactory<Constraint, DatabricksSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Constraint constraint) {
		if (constraint instanceof ForeignKeyConstraint fk && fk.isVirtual())
			return List.of();
		if (constraint.getTableName() == null || constraint.getName() == null || constraint.getName().isBlank())
			throw new IllegalArgumentException("DROP CONSTRAINT requires a name and owning table");
		var builder = createSqlBuilder(getDialect());
		builder._add("ALTER TABLE ")._add(getDialect().getObjectFullName(constraint.getCatalogName(),
				constraint.getSchemaName(), constraint.getTableName()))._add(" DROP CONSTRAINT ")
				.name(constraint.getName());
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP, constraint));
	}
}
