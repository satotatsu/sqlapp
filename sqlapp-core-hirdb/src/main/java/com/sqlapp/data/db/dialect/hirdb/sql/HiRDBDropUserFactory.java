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
import com.sqlapp.data.schemas.User;
import com.sqlapp.util.AbstractSqlBuilder;

/** Revokes CONNECT; callers must first remove owned schemas and DBA rights. */
public class HiRDBDropUserFactory extends SimpleSqlFactory<User, AbstractSqlBuilder<?>> {
	/** Creates the factory. */
	public HiRDBDropUserFactory() {
	}

	@Override
	public List<SqlOperation> createSql(User user) {
		if ("Y".equals(user.getSpecifics().get("hirdb.AUDIT_PRIVILEGE")))
			throw new UnsupportedOperationException(
					"HiRDB auditor registration/removal requires administrator lifecycle commands; it is not an ordinary CONNECT account");
		if (user.getName() == null || user.getName().isBlank())
			throw new IllegalArgumentException("HiRDB account removal requires a name");
		var b = createSqlBuilder();
		b._add("REVOKE CONNECT FROM ").name(user);
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, b, SqlType.DROP, user);
		return result;
	}
}
