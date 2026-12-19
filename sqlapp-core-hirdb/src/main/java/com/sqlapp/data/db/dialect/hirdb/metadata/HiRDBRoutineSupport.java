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

import java.sql.SQLException;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.NamedArgument;
import com.sqlapp.jdbc.ExResultSet;

/** Shared decoding for the batched procedure/function parameter joins. */
final class HiRDBRoutineSupport {
	private HiRDBRoutineSupport() {
	}

	static void readExecutionProperties(com.sqlapp.data.schemas.Routine<?> routine, ExResultSet rs)
			throws SQLException {
		String language = getString(rs, "EXTERNAL_LANGUAGE"), body = getString(rs, "ROUTINE_BODY");
		if (language != null)
			routine.setLanguage(language);
		else if ("S".equals(body))
			routine.setLanguage("SQL");
		String className = getString(rs, "CLASS_NAME");
		if (className != null)
			routine.setClassName(className);
		for (String field : java.util.List.of("ROUTINE_BODY", "EXTERNAL_NAME", "PARAMETER_STYLE", "JAR_NAME",
				"DYNAMIC_RESULT_SETS")) {
			String value = getString(rs, field);
			if (value != null)
				routine.getSpecifics().put("hirdb." + field, value);
		}
	}

	static NamedArgument readParameter(Dialect dialect, ExResultSet rs) throws SQLException {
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
			if (!dialect.setDbType(type, precision, scale, argument))
				throw new SQLException("Unsupported HiRDB function parameter type: " + type);
		}
		int max = rs.getInt("MAX_ELM");
		if (!rs.wasNull()) {
			if (max < 2 || max > 30000)
				throw new SQLException("Invalid HiRDB parameter array bound: " + max);
			argument.setArrayDimension(1).setArrayDimensionLowerBound(1).setArrayDimensionUpperBound(max);
		}
		String charset = getString(rs, "PARMCSET_NAME");
		if (charset != null) {
			argument.setCharacterSet(charset);
			argument.getSpecifics().put("hirdb.PARMCSET_SCHEMA", getString(rs, "PARMCSET_SCHEMA"));
		}
		String mode = getString(rs, "PARAMETER_MODE");
		argument.setDirection(
				mode == null || mode.equals("NONE") || mode.equals("IN") ? com.sqlapp.jdbc.sql.ParameterDirection.Input
						: switch (mode) {
						case "OUT", "NOUT" -> com.sqlapp.jdbc.sql.ParameterDirection.Output;
						case "INOUT" -> com.sqlapp.jdbc.sql.ParameterDirection.Inout;
						default -> throw new SQLException("Unknown HiRDB parameter mode: " + mode);
						});
		return argument;
	}

	private static String getString(ExResultSet rs, String name) throws SQLException {
		return com.sqlapp.util.CommonUtils.rtrim(rs.getString(name));
	}
}
