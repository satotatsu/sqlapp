/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import java.util.Set;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.schemas.*;

/**
 * Recreates SQL scalar/table functions from the canonical model or complete
 * native DDL.
 */
public class DatabricksCreateFunctionFactory extends CreateFunctionFactory {
	@Override
	public List<SqlOperation> createSql(Function function) {
		if (function.getDefinition() != null && !function.getDefinition().isEmpty())
			return super.createSql(function);
		if (function.getName() == null || function.getName().isBlank() || function.getStatement() == null
				|| function.getStatement().isEmpty())
			throw new IllegalArgumentException(
					"Databricks SQL function requires a name and RETURN body, or a complete CREATE definition");
		if (!"SQL".equalsIgnoreCase(function.getSpecifics().getOrDefault("databricks.language", "SQL")))
			throw new UnsupportedOperationException("Non-SQL functions require complete native CREATE definitions");
		if (function.getOnNullCall() != null || function.getStable() != null)
			throw new UnsupportedOperationException(
					"Databricks function null-call/stability flags require explicit native DDL");
		DatabricksSqlBuilder builder = (DatabricksSqlBuilder) createSqlBuilder();
		builder._add("CREATE FUNCTION ").name(function, getOptions().isDecorateSchemaName())._add(" (");
		int index = 0;
		boolean defaultSeen = false;
		for (NamedArgument argument : function.getArguments()) {
			if (argument.getArrayDimension() > 0
					|| argument.getDirection() != null
							&& argument.getDirection() != com.sqlapp.jdbc.sql.ParameterDirection.Input
					|| Boolean.TRUE.equals(argument.getReadonly()))
				throw new UnsupportedOperationException(
						"Databricks function arguments require IN parameters and native ARRAY type expressions");
			if (argument.getName() == null || argument.getName().isBlank())
				throw new IllegalArgumentException("Function arguments require names");
			if (defaultSeen && argument.getDefaultValue() == null)
				throw new IllegalArgumentException("Required arguments cannot follow defaulted arguments");
			builder.comma(index++ > 0).name(argument.getName()).space().typeDefinition(argument.getDataType(),
					argument.getDataTypeName(), argument.getLength(), argument.getScale());
			if (argument.getDefaultValue() != null) {
				builder._add(" DEFAULT ")._add(argument.getDefaultValue());
				defaultSeen = true;
			}
			if (argument.getRemarks() != null)
				builder._add(" COMMENT ").sqlChar(argument.getRemarks());
		}
		builder._add(") RETURNS ");
		if (function.getFunctionType() == FunctionType.Table) {
			if (function.getReturning().getTable() == null || function.getReturning().getTable().getColumns().isEmpty())
				throw new IllegalArgumentException("Table functions require result columns");
			builder._add("TABLE (");
			index = 0;
			for (Column column : function.getReturning().getTable().getColumns()) {
				builder.comma(index++ > 0).name(column.getName()).space().typeDefinition(column.getDataType(),
						column.getDataTypeName(), column.getLength(), column.getScale());
				if (column.getRemarks() != null)
					builder._add(" COMMENT ").sqlChar(column.getRemarks());
			}
			builder._add(")");
		} else {
			var returning = function.getReturning();
			if (returning.getArrayDimension() > 0 || returning.getTable() != null)
				throw new IllegalArgumentException("Supply an unambiguous scalar return type with native ARRAY syntax");
			builder.typeDefinition(returning.getDataType(), returning.getDataTypeName(), returning.getLength(),
					returning.getScale());
		}
		builder._add(" LANGUAGE SQL");
		String deterministic = function.getSpecifics().get("databricks.deterministic");
		if (deterministic != null) {
			if (Set.of("YES", "true").contains(deterministic))
				builder._add(" DETERMINISTIC");
			else if (Set.of("NO", "false").contains(deterministic))
				builder._add(" NOT DETERMINISTIC");
			else
				throw new IllegalArgumentException("Invalid Databricks deterministic flag");
		}
		if (function.getRemarks() != null)
			builder._add(" COMMENT ").sqlChar(function.getRemarks());
		builder._add(" RETURN ")._add(function.getStatement());
		return List.of(new SqlOperation(builder.toString(), SqlType.CREATE, function));
	}
}
