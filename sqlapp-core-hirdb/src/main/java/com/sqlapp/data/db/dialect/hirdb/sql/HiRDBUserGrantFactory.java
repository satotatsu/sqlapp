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
package com.sqlapp.data.db.dialect.hirdb.sql;

import java.util.*;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;
import com.sqlapp.util.AbstractSqlBuilder;

/** Native account rights, without delegation options. */
public class HiRDBUserGrantFactory extends SimpleSqlFactory<UserPrivilege, AbstractSqlBuilder<?>> {
	/** Creates the factory. */
	public HiRDBUserGrantFactory() {
	}

	/**
	 * Selects the native operation.
	 * 
	 * @return whether this operation revokes rights
	 */
	protected boolean revoke() {
		return false;
	}

	@Override
	public List<SqlOperation> createSql(UserPrivilege value) {
		if (value.getGranteeName() == null || value.getGranteeName().isBlank())
			throw new IllegalArgumentException("HiRDB user privilege requires a grantee");
		if ("AUDIT".equals(value.getPrivilege()))
			throw new UnsupportedOperationException(
					"HiRDB auditor registration is an administrator operation; GRANT AUDIT only changes the current auditor password, not a grantee right");
		if (value.getPrivilege() == null || !Set.of("DBA", "SCHEMA", "CONNECT").contains(value.getPrivilege())
				|| value.isAdmin() || value.isGrantable()
				|| value.getState() != null && value.getState() != PrivilegeState.Grant)
			throw new UnsupportedOperationException("HiRDB supports DBA/SCHEMA/CONNECT without delegation or deny");
		if (!revoke() && "CONNECT".equals(value.getPrivilege()))
			throw new IllegalArgumentException("Use User CREATE with an explicit password to grant CONNECT");
		var b = createSqlBuilder();
		b._add(revoke() ? "REVOKE " : "GRANT ")._add(value.getPrivilege())._add(revoke() ? " FROM " : " TO ")
				.name(value.getGranteeName());
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, b, revoke() ? SqlType.REVOKE : SqlType.GRANT, value);
		return result;
	}
}
