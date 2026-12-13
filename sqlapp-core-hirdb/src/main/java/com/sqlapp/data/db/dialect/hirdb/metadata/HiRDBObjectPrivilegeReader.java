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
import com.sqlapp.data.db.metadata.ObjectPrivilegeReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Reads explicit table grants in one query; implicit owner rights are not
 * replayed.
 */
public class HiRDBObjectPrivilegeReader extends ObjectPrivilegeReader {
	/**
	 * Creates a reader.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBObjectPrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ParametersContext defaultParametersContext(Connection connection) {
		var context = super.defaultParametersContext(connection);
		context.put("schemaName", nativeCaseString(connection, getSchemaName()));
		return context;
	}

	@Override
	protected List<ObjectPrivilege> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		List<ObjectPrivilege> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("privileges.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String area = getString(rs, "RDAREA_NAME");
				if (area != null) {
					result.add(new ObjectPrivilege().setObjectName(area).setGranteeName(getString(rs, "GRANTEE"))
							.setPrivilege("RDAREA").setHierachy(false).setState(PrivilegeState.Grant));
					return;
				}
				String schema = getString(rs, "TABLE_SCHEMA");
				if (getReaderOptions().isExcludeSystemObjects() && "MASTER".equals(schema))
					return;
				if (java.util.Objects.equals(getString(rs, "GRANTEE"), getString(rs, "GRANTOR")))
					return;
				for (String privilege : List.of("SELECT", "INSERT", "UPDATE", "DELETE")) {
					String value = getString(rs, privilege + "_PRIVILEGE");
					if (value == null || !List.of("Y", "N", "G").contains(value))
						throw new SQLException("Unknown HiRDB privilege flag: " + value);
					if ("Y".equals(value))
						result.add(new ObjectPrivilege().setSchemaName(schema)
								.setObjectName(getString(rs, "TABLE_NAME")).setGrantorName(getString(rs, "GRANTOR"))
								.setGranteeName(getString(rs, "GRANTEE")).setPrivilege(privilege).setHierachy(false)
								.setState(PrivilegeState.Grant));
				}
			}
		});
		return result;
	}
}
