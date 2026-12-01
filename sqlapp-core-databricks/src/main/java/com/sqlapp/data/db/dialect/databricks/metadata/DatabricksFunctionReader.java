/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.metadata;

import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.*;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * SQL scalar/table functions; parameter/result metadata is batched, defaults
 * require DESCRIBE.
 */
public class DatabricksFunctionReader extends FunctionReader {
	public DatabricksFunctionReader(Dialect d) {
		super(d);
	}

	@Override
	protected List<Function> doGetAll(Connection c, ParametersContext p, ProductVersionInfo v) {
		DatabricksMetadataSupport.normalize(p);
		List<Function> result = new ArrayList<>();
		Map<List<String>, Function> grouped = new LinkedHashMap<>();
		execute(c, getSqlNodeCache().getString("functions.sql"), p, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				List<String> key = Arrays.asList(getString(rs, "routine_catalog"), getString(rs, "routine_schema"),
						getString(rs, "routine_name"));
				Function f = grouped.get(key);
				if (f == null) {
					f = new Function(key.get(2));
					f.setDialect(getDialect());
					f.setCatalogName(key.get(0));
					f.setSchemaName(key.get(1));
					f.setRemarks(getString(rs, "remarks"));
					f.setStatement(getString(rs, "routine_definition"));
					f.getSpecifics().put("databricks.language", getString(rs, "routine_body"));
					f.getSpecifics().put("databricks.deterministic", getString(rs, "is_deterministic"));
					String kind = getString(rs, "data_type");
					if ("TABLE".equalsIgnoreCase(kind) || "TABLE_TYPE".equalsIgnoreCase(kind)) {
						f.setFunctionType(FunctionType.Table);
						f.getReturning().toTable();
					} else if (!getDialect().setDbType(getString(rs, "full_data_type"), null, null, f.getReturning())) {
						throw new SQLException("Unsupported Databricks function return type: " + f.getName());
					}
					result.add(f);
					grouped.put(key, f);
				}
				String name = getString(rs, "parameter_name");
				if (name != null) {
					NamedArgument argument = new NamedArgument(name);
					argument.setDialect(getDialect());
					if (!getDialect().setDbType(getString(rs, "parameter_type"), null, null, argument))
						throw new SQLException("Unsupported Databricks parameter type: " + name);
					argument.setRemarks(getString(rs, "parameter_comment"));
					f.getArguments().add(argument);
				}
			}
		});
		if (result.stream().anyMatch(f -> f.getFunctionType() == FunctionType.Table)) {
			execute(c, getSqlNodeCache().getString("function_columns.sql"), p, new ResultSetNextHandler() {
				@Override
				public void handleResultSetNext(ExResultSet rs) throws SQLException {
					Function f = grouped.get(Arrays.asList(getString(rs, "routine_catalog"),
							getString(rs, "routine_schema"), getString(rs, "routine_name")));
					if (f == null || f.getFunctionType() != FunctionType.Table)
						throw new SQLException("Unresolved Databricks table-function result");
					Column column = new Column(getString(rs, "column_name"));
					if (column.getName() == null
							|| !getDialect().setDbType(getString(rs, "full_data_type"), null, null, column))
						throw new SQLException("Unsupported Databricks table-function result column");
					column.setRemarks(getString(rs, "remarks"));
					f.getReturning().getTable().getColumns().add(column);
				}
			});
		}
		for (Function f : result) {
			if (!"SQL".equals(f.getSpecifics().get("databricks.language")))
				throw new UnsupportedOperationException(
						"Only SQL functions have a reproducible Databricks definition: " + f.getName());
			if (f.getStatement() == null || f.getStatement().isEmpty())
				throw new IllegalStateException(
						"Databricks routine definition is unavailable; owner privileges required: " + f.getName());
			if (f.getFunctionType() == FunctionType.Table && f.getReturning().getTable().getColumns().isEmpty())
				throw new IllegalStateException(
						"Databricks table-function result columns are unavailable: " + f.getName());
			String name = getDialect().getObjectFullName(f.getCatalogName(), f.getSchemaName(), f.getName());
			try (var st = c.createStatement(); var rs = st.executeQuery("DESCRIBE FUNCTION EXTENDED " + name)) {
				List<String> lines = new ArrayList<>();
				while (rs.next())
					lines.add(rs.getString(1));
				List<String> declarations = inputDeclarations(lines);
				if (declarations.size() != f.getArguments().size())
					throw new IllegalStateException(
							"Databricks parameter description does not match metadata: " + name);
				for (int i = 0; i < declarations.size(); i++) {
					NamedArgument argument = f.getArguments().get(i);
					argument.setDefaultValue(
							defaultExpression(declarations.get(i), argument.getRemarks(), argument.getName()));
				}
			} catch (SQLException e) {
				throw new IllegalStateException("Cannot describe Databricks function " + name, e);
			}
		}
		return result;
	}

	/**
	 * Extracts only the Input section; DESCRIBE has no bulk equivalent for
	 * defaults.
	 */
	public static List<String> inputDeclarations(List<String> lines) {
		List<String> result = new ArrayList<>();
		boolean input = false;
		StringBuilder pending = new StringBuilder();
		for (String raw : lines.stream().flatMap(String::lines).toList()) {
			String line = pending.isEmpty() ? raw.strip() : raw;
			if (pending.isEmpty() && line.startsWith("Input:")) {
				input = true;
				line = line.substring(6).strip();
			} else if (input && pending.isEmpty() && line.startsWith("Returns:"))
				return result;
			else if (!input)
				continue;
			if (!pending.isEmpty() || !line.isEmpty() && !line.equals("()")) {
				if (!pending.isEmpty())
					pending.append('\n');
				pending.append(line);
				boolean closed = true;
				try {
					for (int i = 0; i < pending.length(); i++)
						if (pending.charAt(i) == '\'' || pending.charAt(i) == '`' || pending.charAt(i) == '"')
							i = com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser
									.quotedEnd(pending.toString(), i) - 1;
				} catch (IllegalArgumentException unclosed) {
					closed = false;
				}
				if (closed) {
					result.add(pending.toString());
					pending.setLength(0);
				}
			}
		}
		throw new IllegalArgumentException("Unrecognized Databricks function Input/Returns sections");
	}

	/**
	 * Removes the separately modeled trailing comment before extracting DEFAULT.
	 */
	public static String defaultExpression(String declaration, String comment) {
		return defaultExpression(declaration, comment, null);
	}

	private static String defaultExpression(String declaration, String comment, String argumentName) {
		if (comment != null) {
			int last = -1;
			for (int i = 0; i < declaration.length(); i++)
				if (declaration.charAt(i) == '\'') {
					last = i;
					i = com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.quotedEnd(declaration, i) - 1;
				}
			if (last < 0)
				throw new IllegalArgumentException("Missing Databricks parameter comment in description");
			declaration = declaration.substring(0, last).strip();
		}
		int nameEnd;
		if (argumentName != null && declaration.startsWith(argumentName) && declaration.length() > argumentName.length()
				&& Character.isWhitespace(declaration.charAt(argumentName.length())))
			nameEnd = argumentName.length();
		else if (declaration.startsWith("`"))
			nameEnd = com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.quotedEnd(declaration, 0);
		else {
			nameEnd = 0;
			while (nameEnd < declaration.length() && !Character.isWhitespace(declaration.charAt(nameEnd)))
				nameEnd++;
		}
		String describedName = declaration.substring(0, nameEnd);
		if (describedName.startsWith("`"))
			describedName = describedName.substring(1, describedName.length() - 1).replace("``", "`");
		if (argumentName != null && !argumentName.equals(describedName))
			throw new IllegalArgumentException("Databricks parameter order/name mismatch");
		declaration = declaration.substring(nameEnd).strip();
		int at = com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.keyword(declaration, "DEFAULT");
		if (at < 0)
			return null;
		String expression = declaration.substring(at + 7).strip();
		if (expression.isEmpty())
			throw new IllegalArgumentException("Missing Databricks parameter default expression");
		return expression;
	}

	public static String signature(List<String> lines) {
		return signature(lines, List.of());
	}

	public static String signature(List<String> lines, List<String> comments) {
		List<String> args = new ArrayList<>();
		boolean reading = false;
		for (String line : lines.stream().flatMap(String::lines).toList()) {
			if (line.startsWith("Input:")) {
				reading = true;
				line = line.substring(6).strip();
			} else if (reading && line.startsWith("Returns:"))
				break;
			else if (!reading)
				continue;
			else
				line = line.strip();
			if (!line.isEmpty() && !line.equals("()")) {
				String comment = args.size() < comments.size() ? comments.get(args.size()) : null;
				if (comment != null) {
					int last = -1;
					for (int i = 0; i < line.length(); i++)
						if (line.charAt(i) == '\'') {
							last = i;
							i = com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.quotedEnd(line, i) - 1;
						}
					if (last < 0)
						throw new IllegalArgumentException("Unrecognized Databricks parameter comment");
					line = line.substring(0, last) + "COMMENT "
							+ com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler.literal(comment);
				}
				args.add(line);
			}
		}
		if (!reading)
			throw new IllegalArgumentException("Unrecognized Databricks function description: missing Input section");
		return String.join(", ", args);
	}

	@Override
	protected RoutineArgumentReader<Function> newRoutineArgumentReader() {
		return null;
	}
}
