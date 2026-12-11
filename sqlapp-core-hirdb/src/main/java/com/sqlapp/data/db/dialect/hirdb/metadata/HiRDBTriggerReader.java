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
import com.sqlapp.data.db.metadata.TriggerReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * One ordered join retrieves every user trigger and all its source fragments.
 */
public class HiRDBTriggerReader extends TriggerReader {
	/** Creates the reader. @param dialect owning dialect */
	public HiRDBTriggerReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Trigger> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		Map<List<String>, Trigger> result = new LinkedHashMap<>();
		Map<List<String>, StringBuilder> text = new LinkedHashMap<>();
		Map<List<String>, Integer> order = new HashMap<>();
		execute(connection, getSqlNodeCache().getString("triggers.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema = getString(rs, "TRIGGER_SCHEMA"), name = getString(rs, "TRIGGER_NAME");
				if (getReaderOptions().isExcludeSystemObjects() && "MASTER".equals(schema))
					return;
				List<String> key = List.of(schema, name);
				int next = order.getOrDefault(key, 0) + 1;
				if (rs.getInt("SOURCE_NO") != next)
					throw new SQLException("Missing or duplicate HiRDB trigger fragment: " + key);
				order.put(key, next);
				Trigger trigger = result.get(key);
				if (trigger == null) {
					trigger = new Trigger(name);
					trigger.setSchemaName(schema);
					trigger.setTable(
							new Table(getString(rs, "TABLE_NAME")).setSchemaName(getString(rs, "TABLE_SCHEMA")));
					String valid = getString(rs, "TRIGGER_VALID");
					if (valid != null)
						trigger.getSpecifics().put("hirdb.VALID", valid);
					result.put(key, trigger);
				}
				String fragment = rs.getString("DEF_SOURCE");
				if (fragment == null)
					throw new SQLException("Missing HiRDB trigger source: " + key);
				text.computeIfAbsent(key, k -> new StringBuilder()).append(fragment);
			}
		});
		text.forEach((key, source) -> {
			try {
				HiRDBSourceSupport.requireCreate(source.toString(), "TRIGGER", key.toString());
			} catch (SQLException ex) {
				throw new IllegalStateException(ex);
			}
			result.get(key).setDefinition(source.toString());
		});
		return new ArrayList<>(result.values());
	}
}
