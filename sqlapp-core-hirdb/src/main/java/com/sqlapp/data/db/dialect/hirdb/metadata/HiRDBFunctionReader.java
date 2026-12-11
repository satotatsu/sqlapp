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
package com.sqlapp.data.db.dialect.hirdb.metadata;

import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.hirdb.HiRDB;
import com.sqlapp.data.db.metadata.FunctionReader;
import com.sqlapp.data.db.metadata.RoutineArgumentReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Function;
import com.sqlapp.data.schemas.NamedArgument;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Fetches complete routine source for the requested set without per-routine
 * argument queries.
 */
public class HiRDBFunctionReader extends FunctionReader {
	/**
	 * Creates the reader.
	 * 
	 * @param dialect configured HiRDB dialect
	 */
	public HiRDBFunctionReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Function> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Function> result = new ArrayList<>();
		var routines = new LinkedHashMap<List<String>, Function>();
		execute(connection, getSqlNodeCache().getString("functions.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema = getString(rs, "ROUTINE_SCHEMA"), name = getString(rs, "ROUTINE_NAME"),
						specific = getString(rs, "SPECIFIC_NAME");
				if (getReaderOptions().isExcludeSystemObjects() && "MASTER".equals(schema))
					return;
				var key = List.of(schema, specific == null ? name : specific);
				var routine = routines.get(key);
				if (routine == null) {
					String source = HiRDBSourceSupport.decode((HiRDB) getDialect(), rs.getBytes("DEF_SOURCE"),
							rs.getInt("SOURCE_SIZE"), schema + "." + name);
					HiRDBSourceSupport.requireCreate(source, "FUNCTION", schema + "." + name);
					routine = new Function(name);
					routine.setSchemaName(schema);
					routine.setSpecificName(specific);
					routine.setDefinition(source);
					routine.setRemarks(getString(rs, "ROUTINE_COMMENT"));
					String valid = getString(rs, "ROUTINE_VALID");
					if (valid != null)
						routine.getSpecifics().put("hirdb.VALID", valid);
					result.add(routine);
					routine.getSpecifics().put("hirdb.parameterCount", Integer.toString(rs.getInt("N_PARAM")));
					routines.put(key, routine);
				}
				int ordinal = rs.getInt("PARAMETER_NO");
				if (!rs.wasNull()) {
					if (ordinal != routine.getArguments().size() + 1)
						throw new SQLException("Missing/duplicate HiRDB function parameter: " + key + " / " + ordinal);
					NamedArgument argument = new NamedArgument(getString(rs, "PARAMETER_NAME"));
					String owner = getString(rs, "UDT_OWNER"), udt = getString(rs, "UDT_NAME");
					if (udt != null) {
						argument.setDataType(com.sqlapp.data.db.datatype.DataType.OTHER);
						argument.getSpecifics().put("hirdb.UDT_OWNER", owner);
						argument.getSpecifics().put("hirdb.UDT_NAME", udt);
					} else {
						String type = getString(rs, "PARAM_DATA_TYPE");
						String length = getString(rs, "PARAM_DATA_LENGTH");
						Long precision = null;
						Integer scale = null;
						if (length != null && !length.isBlank()) {
							String value = length.strip();
							if (value.startsWith("(") && value.endsWith(")"))
								value = value.substring(1, value.length() - 1);
							if (!value.matches("\\s*[0-9]+\\s*(?:,\\s*[0-9]+\\s*)?"))
								throw new SQLException("Invalid HiRDB parameter length: " + length);
							String[] parts = value.split(",");
							precision = Long.valueOf(parts[0].strip());
							if (parts.length == 2)
								scale = Integer.valueOf(parts[1].strip());
						}
						String lob = getString(rs, "PARAM_LOB_LENGTH");
						if (lob != null && !lob.isBlank()) {
							precision = Long.valueOf(lob.strip());
							String unit = getString(rs, "PARAM_LOB_LENGTH_TYPE");
							long factor = unit == null || unit.isBlank() ? 1 : switch (unit) {
							case "K" -> 1024L;
							case "M" -> 1048576L;
							case "G" -> 1073741824L;
							default -> throw new SQLException("Unknown LOB length unit: " + unit);
							};
							precision = Math.multiplyExact(precision, factor);
						}
						if (!getDialect().setDbType(type, precision, scale, argument))
							throw new SQLException("Unsupported HiRDB function parameter type: " + type);
					}
					if (rs.getObject("MAX_ELM") != null)
						argument.setArrayDimension(1);
					String charset = getString(rs, "PARMCSET_NAME");
					if (charset != null) {
						argument.setCharacterSet(charset);
						argument.getSpecifics().put("hirdb.PARMCSET_SCHEMA", getString(rs, "PARMCSET_SCHEMA"));
					}
					routine.getArguments().add(argument);
				}
			}
		});
		for (var routine : result)
			if (Integer.parseInt(routine.getSpecifics().get("hirdb.parameterCount")) != routine.getArguments().size())
				throw new IllegalStateException("Incomplete HiRDB function signature: " + routine.getName());
		return result;
	}

	@Override
	protected RoutineArgumentReader<?> newRoutineArgumentReader() {
		return null;
	}
}
