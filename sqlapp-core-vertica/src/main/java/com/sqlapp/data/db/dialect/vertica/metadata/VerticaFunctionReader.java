/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.vertica.metadata;

import java.sql.Connection;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.FunctionReader;
import com.sqlapp.data.db.metadata.RoutineArgumentReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Function;
import com.sqlapp.data.schemas.FunctionReturning;
import com.sqlapp.data.schemas.NamedArgument;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.util.TripleKeyMap;

/**
 * Virtica Function Reader
 * 
 * @author satoh
 * 
 */
public class VerticaFunctionReader extends FunctionReader {

	protected VerticaFunctionReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Function> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNode(productVersionInfo);
		final TripleKeyMap<String, String, String, Function> map = new TripleKeyMap<String, String, String, Function>();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Function function = createFunction(rs);
				map.put(function.getCatalogName(), function.getSchemaName(), function.getSpecificName(), function);
			}
		});
		return map.toList();
	}

	protected Function createFunction(ExResultSet rs) throws SQLException {
		Function obj = new Function(getString(rs, FUNCTION_NAME));
		obj.setSchemaName(getString(rs, SCHEMA_NAME));
		obj.setStatement(getString(rs, "FUNCTION_DEFINITION"));
		obj.setRemarks(getString(rs, "COMMENT"));
		setReturning(rs, obj);
		String args = getString(rs, "FUNCTION_ARGUMENT_TYPE");
		obj.setSpecificName(createSpecificName(obj.getName(), args));
		String kind = getString(rs, "PROCEDURE_TYPE");
		if (kind != null && !kind.isBlank()) {
			obj.getSpecifics().put("PROCEDURE_TYPE", kind);
			if (!kind.trim().equalsIgnoreCase("User Defined Function"))
				obj.setSpecificName(obj.getSpecificName() + " [" + kind + "]");
		}
		if (args != null)
			obj.getSpecifics().put("FUNCTION_ARGUMENT_TYPE", args);
		String returns = getString(rs, "FUNCTION_RETURN_TYPE");
		if (returns != null)
			obj.getSpecifics().put("FUNCTION_RETURN_TYPE", returns);
		for (String split : splitArguments(args)) {
			NamedArgument argument = createNamedArgument(split);
			obj.getArguments().add(argument);
		}
		this.setSpecifics(rs, "VOLATILITY", obj);
		this.setSpecifics(rs, "IS_FENCED", obj);
		this.setSpecifics(rs, "IS_STRICT", obj);
		return obj;
	}

	protected String createSpecificName(String functionName, String parameters) {
		return functionName + "(" + (parameters == null ? "" : parameters.trim()) + ")";
	}

	protected void setReturning(ExResultSet rs, Function obj) throws SQLException {
		String data_type = getString(rs, "FUNCTION_RETURN_TYPE");
		if (data_type == null || data_type.isBlank())
			return;
		// A transform can return several columns. FunctionReturning represents one
		// value; retain the complete catalog signature in specifics instead of
		// coercing a return-column list into a single scalar type.
		if (splitArguments(data_type).size() > 1)
			return;
		FunctionReturning ret = obj.getReturning();
		ret.setDataTypeName(data_type);
		this.getDialect().setDbType(data_type, null, null, ret);
	}

	protected NamedArgument createNamedArgument(String parameter) throws SQLException {
		// UDx signatures can contain unnamed multiword native types. Resolve the
		// complete type before interpreting its first word as an argument name.
		NamedArgument unnamed = new NamedArgument();
		this.getDialect().setDbType(parameter.trim(), null, null, unnamed);
		if (unnamed.getDataType() != null && unnamed.getDataType() != com.sqlapp.data.db.datatype.DataType.OTHER)
			return unnamed;
		NamedArgument obj = new NamedArgument();
		Matcher matcher = NAMED_ARGUMENT_PATTERN.matcher(parameter);
		if (matcher.matches()) {
			obj.setName(unquoteArgumentName(matcher.group(1)));
			this.getDialect().setDbType(matcher.group(2), null, null, obj);
		} else {
			this.getDialect().setDbType(parameter.trim(), null, null, obj);
		}
		return obj;
	}

	protected List<String> splitArguments(String parameters) {
		List<String> result = new ArrayList<>();
		if (parameters == null || parameters.trim().isEmpty()) {
			return result;
		}
		int start = 0;
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < parameters.length(); i++) {
			char c = parameters.charAt(i);
			if (quote != 0) {
				if (c == quote) {
					if (i + 1 < parameters.length() && parameters.charAt(i + 1) == quote)
						i++;
					else
						quote = 0;
				}
				continue;
			}
			if (c == '\'' || c == '"') {
				quote = c;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				if (depth == 0)
					throw new IllegalArgumentException("Unbalanced Vertica routine arguments: " + parameters);
				depth--;
			} else if (c == ',' && depth == 0) {
				addArgument(result, parameters.substring(start, i));
				start = i + 1;
			}
		}
		if (quote != 0 || depth != 0)
			throw new IllegalArgumentException("Unbalanced Vertica routine arguments: " + parameters);
		addArgument(result, parameters.substring(start));
		return result;
	}

	private static void addArgument(List<String> result, String value) {
		if (value.isBlank())
			throw new IllegalArgumentException("Empty Vertica routine argument");
		result.add(value.trim());
	}

	static String unquoteArgumentName(String name) {
		return name.startsWith("\"") && name.endsWith("\"") ? name.substring(1, name.length() - 1).replace("\"\"", "\"")
				: name;
	}

	private static final Pattern NAMED_ARGUMENT_PATTERN = Pattern.compile("\\s*(\"(?:\"\"|[^\"])+\"|\\S+)\\s+(.+)");

	protected SqlNode getSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("functions.sql");
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.metadata.RoutineReader#newRoutineArgumentReader()
	 */
	@Override
	protected RoutineArgumentReader<?> newRoutineArgumentReader() {
		return null;
	}
}
