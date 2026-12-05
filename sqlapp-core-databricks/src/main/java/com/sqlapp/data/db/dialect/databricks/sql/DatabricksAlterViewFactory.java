/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.*;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.schemas.*;

/**
 * ALTER VIEW retains ownership/grants rather than dropping and recreating the
 * view.
 */
public class DatabricksAlterViewFactory extends AbstractSqlFactory<View, DatabricksSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(View view) {
		if (view.getName() == null || view.getName().isBlank())
			throw new IllegalArgumentException("ALTER VIEW requires a name");
		if (view.getStatement() == null || view.getStatement().isEmpty()
				|| view.getDefinition() != null && !view.getDefinition().isEmpty())
			throw new IllegalArgumentException("ALTER VIEW requires a query in statement and no complete definition");
		var builder = createSqlBuilder(getDialect());
		builder._add("ALTER VIEW ").name(view, getOptions().isDecorateSchemaName())._add(" AS ")
				._add(view.getStatement());
		return List.of(new SqlOperation(builder.toString(), SqlType.ALTER, view));
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		View before = difference.getOriginal(View.class), after = difference.getTarget(View.class);
		Table comparison = after.clone();
		comparison.setStatement(before.getStatement());
		comparison.setRemarks(before.getRemarks());
		comparison.setName(before.getName());
		comparison.setDefinition(before.getDefinition());
		if (!before.equals(comparison))
			throw new UnsupportedOperationException(
					"ALTER VIEW supports query, comment and same-schema name changes only");
		List<SqlOperation> result = new ArrayList<>();
		if (!Objects.equals(before.getName(), after.getName())) {
			var builder = createSqlBuilder(getDialect());
			builder._add("ALTER VIEW ").name(before, getOptions().isDecorateSchemaName())._add(" RENAME TO ")
					.name(after, getOptions().isDecorateSchemaName());
			result.add(new SqlOperation(builder.toString(), SqlType.ALTER, before, after));
		}
		if (!Objects.equals(before.getStatement(), after.getStatement()))
			result.addAll(createSql(after));
		else if (!Objects.equals(before.getDefinition(), after.getDefinition()))
			throw new UnsupportedOperationException(
					"Changing complete view DDL requires an explicit query in statement");
		if (!Objects.equals(before.getRemarks(), after.getRemarks())) {
			var factory = new DatabricksSetCommentFactory();
			factory.setSqlFactoryRegistry(getSqlFactoryRegistry());
			factory.setDialect(getDialect());
			factory.setOptions(getOptions());
			factory.setTableOptions(getTableOptions());
			result.addAll(factory.createSql(after));
		}
		return result;
	}
}
