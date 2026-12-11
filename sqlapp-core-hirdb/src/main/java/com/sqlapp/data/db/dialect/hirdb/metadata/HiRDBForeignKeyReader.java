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

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Reads HiRDB foreign keys in one dictionary query. */
public class HiRDBForeignKeyReader extends ForeignKeyConstraintReader {
	/**
	 * Creates this HiRDB component.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBForeignKeyReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<ForeignKeyConstraint> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		List<ForeignKeyConstraint> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("foreignKeys.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				ForeignKeyConstraint key = new ForeignKeyConstraint(getString(rs, "CONSTRAINT_NAME"));
				key.setSchemaName(getString(rs, "TABLE_SCHEMA"));
				key.setTableName(getString(rs, "TABLE_NAME"));
				key.setRelatedTableSchemaName(getString(rs, "R_OWNER"));
				key.setRelatedTableName(getString(rs, "R_TABLE_NAME"));
				for (String name : names(getString(rs, "COLUMN_NAME")))
					key.getColumns().add(new Column(name));
				for (String name : names(getString(rs, "R_COLUMN_NAME")))
					key.getRelatedColumns().add(name);
				if (key.getColumns().size() != rs.getInt("COLUMN_COUNT")
						|| key.getRelatedColumns().size() != key.getColumns().size())
					throw new SQLException("HiRDB foreign key column count mismatch: " + key.getName());
				key.setDeleteRule(rule(getString(rs, "DELETE_RULE")));
				key.setUpdateRule(rule(getString(rs, "UPDATE_RULE")));
				if ("C".equals(getString(rs, "CHECK_PEND")))
					key.getSpecifics().put("hirdb.CHECK_PEND", "C");
				result.add(key);
			}
		});
		return result;
	}

	static CascadeRule rule(String value) throws SQLException {
		return switch (value) {
		case "CASCADE" -> CascadeRule.Cascade;
		case "RESTRICT" -> CascadeRule.Restrict;
		default -> throw new SQLException("Unknown HiRDB referential rule: " + value);
		};
	}

	static List<String> names(String value) throws SQLException {
		if (value == null)
			throw new SQLException("Missing HiRDB key column list");
		Matcher matcher = Pattern.compile("\\G\\s*\"((?:[^\"]|\"\")+)\"\\s*(,|$)").matcher(value);
		List<String> result = new ArrayList<>();
		int end = 0;
		while (matcher.find()) {
			result.add(matcher.group(1).replace("\"\"", "\""));
			end = matcher.end();
		}
		if (result.isEmpty() || end != value.length() || value.stripTrailing().endsWith(","))
			throw new SQLException("Invalid HiRDB key column list: " + value);
		return result;
	}
}
