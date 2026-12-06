/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import java.util.regex.Pattern;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.Function;
import com.sqlapp.data.schemas.DbObjectDifference;

/** Replaces a routine definition without a separate DROP interval. */
public class DatabricksAlterFunctionFactory extends DatabricksCreateFunctionFactory {
	private static final Pattern CREATE = Pattern.compile("(?is)^\\s*CREATE\\s+(?:OR\\s+REPLACE\\s+)?FUNCTION\\b");

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Function before = difference.getOriginal(Function.class), after = difference.getTarget(Function.class);
		if (!java.util.Objects.equals(before.getName(), after.getName())
				|| !java.util.Objects.equals(before.getSchemaName(), after.getSchemaName())
				|| !java.util.Objects.equals(before.getCatalogName(), after.getCatalogName()))
			throw new UnsupportedOperationException("Function replacement cannot rename or relocate a routine");
		return createSql(after);
	}

	@Override
	public List<SqlOperation> createSql(Function function) {
		return super.createSql(function).stream().map(operation -> {
			var matcher = CREATE.matcher(operation.getSqlText());
			if (!matcher.find())
				throw new IllegalArgumentException("Function replacement requires a CREATE FUNCTION definition");
			return new SqlOperation(matcher.replaceFirst("CREATE OR REPLACE FUNCTION"), SqlType.ALTER, function);
		}).toList();
	}
}
