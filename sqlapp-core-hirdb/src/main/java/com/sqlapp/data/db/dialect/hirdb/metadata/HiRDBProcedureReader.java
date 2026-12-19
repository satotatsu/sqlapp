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
import com.sqlapp.data.db.metadata.ProcedureReader;
import com.sqlapp.data.db.metadata.RoutineArgumentReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Procedure;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Fetches complete routine source for the requested set without per-routine
 * argument queries.
 */
public class HiRDBProcedureReader extends ProcedureReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect configured HiRDB dialect
	 */
	public HiRDBProcedureReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Procedure> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Procedure> result = new ArrayList<>();
		var routines = new LinkedHashMap<List<String>, Procedure>();
		execute(connection, getSqlNodeCache().getString("procedures.sql"), context, new HiRDBResultSetNextHandler() {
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
					HiRDBSourceSupport.requireCreate(source, "PROCEDURE", schema + "." + name);
					routine = new Procedure(name);
					routine.setSchemaName(schema);
					routine.setSpecificName(specific);
					routine.setDefinition(source);
					HiRDBRoutineSupport.readExecutionProperties(routine, rs);
					routine.setRemarks(getString(rs, "ROUTINE_COMMENT"));
					String valid = getString(rs, "ROUTINE_VALID");
					if (valid != null)
						routine.getSpecifics().put("hirdb.VALID", valid);
					result.add(routine);
					int count = rs.getInt("N_PARAM");
					if (rs.wasNull() || count < 0)
						throw new SQLException("Missing/invalid HiRDB procedure parameter count: " + key);
					routine.getSpecifics().put("hirdb.parameterCount", Integer.toString(count));
					routines.put(key, routine);
				}
				int ordinal = rs.getInt("PARAMETER_NO");
				if (!rs.wasNull()) {
					if (ordinal != routine.getArguments().size() + 1)
						throw new SQLException("Missing/duplicate HiRDB procedure parameter: " + key + " / " + ordinal);
					var argument = HiRDBRoutineSupport.readParameter(getDialect(), rs);
					routine.getArguments().add(argument);
				}
			}
		});
		for (var routine : result)
			if (Integer.parseInt(routine.getSpecifics().get("hirdb.parameterCount")) != routine.getArguments().size())
				throw new IllegalStateException("Incomplete HiRDB procedure signature: " + routine.getName());
		return result;
	}

	@Override
	protected RoutineArgumentReader<?> newRoutineArgumentReader() {
		return null;
	}
}
