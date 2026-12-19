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
import com.sqlapp.data.db.metadata.UserReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;

/** Reads native accounts without retrieving authentication secrets. */
public class HiRDBUserReader extends UserReader {
	/**
	 * Creates the reader.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBUserReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<User> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<User> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("users.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String dba = getString(rs, "DBA_PRIVILEGE"), schema = getString(rs, "SCHEMA_PRIVILEGE");
				if (!Set.of("Y", "N").contains(dba) || !Set.of("Y", "N", "S").contains(schema))
					throw new SQLException("Unknown HiRDB user privilege flags");
				var user = new User(getString(rs, "USER_ID")).setAdmin("Y".equals(dba));
				user.getSpecifics().put("hirdb.SCHEMA_PRIVILEGE", schema);
				String audit=getString(rs,"AUDIT_PRIVILEGE");
                if(audit!=null && !Set.of("Y","N").contains(audit))throw new SQLException("Unknown audit privilege flag");
                if(audit!=null)user.getSpecifics().put("hirdb.AUDIT_PRIVILEGE",audit);
                String os = getString(rs, "OS_AUTH");
				if (os != null)
					user.getSpecifics().put("hirdb.OS_AUTH", os);
				result.add(user);
			}
		});
		return result;
	}
}
