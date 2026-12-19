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
import com.sqlapp.data.db.metadata.UserPrivilegeReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;

/** Reads CONNECT, DBA and explicit SCHEMA rights in one catalog query. */
public class HiRDBUserPrivilegeReader extends UserPrivilegeReader {
	/**
	 * Creates the reader.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBUserPrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<UserPrivilege> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		List<UserPrivilege> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("users.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String dba = getString(rs, "DBA_PRIVILEGE"), schema = getString(rs, "SCHEMA_PRIVILEGE");
				if (!Set.of("Y", "N").contains(dba) || !Set.of("Y", "N", "S").contains(schema))
					throw new SQLException("Unknown HiRDB user privilege flags");
				for (String right : List.of("CONNECT", "DBA", "SCHEMA", "AUDIT"))
					if (right.equals("CONNECT") || right.equals("DBA") && "Y".equals(dba)
							|| right.equals("SCHEMA") && "Y".equals(schema)
                            || right.equals("AUDIT") && "Y".equals(getString(rs,"AUDIT_PRIVILEGE")))
						result.add(new UserPrivilege().setGranteeName(getString(rs, "USER_ID")).setPrivilege(right)
								.setState(PrivilegeState.Grant));
			}
		});
		return result;
	}
}
