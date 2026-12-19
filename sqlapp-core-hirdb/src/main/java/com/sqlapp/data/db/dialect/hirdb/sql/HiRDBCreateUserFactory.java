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

/**
 * Creates an authenticated native account; secrets must be explicitly supplied.
 */
public class HiRDBCreateUserFactory extends SimpleSqlFactory<User, AbstractSqlBuilder<?>> {
	/** Creates the factory. */
	public HiRDBCreateUserFactory() {
	}

	@Override
	public List<SqlOperation> createSql(User user) {
		if ("Y".equals(user.getSpecifics().get("hirdb.AUDIT_PRIVILEGE")))
			throw new UnsupportedOperationException(
					"HiRDB auditor registration/removal requires administrator lifecycle commands; it is not an ordinary CONNECT account");
		if (user.getName() == null || user.getName().isBlank() || user.getPassword() == null
				|| user.getPassword().isBlank())
			throw new IllegalArgumentException("HiRDB account creation requires name and explicit password");
		if (user.getDefaultSchemaName() != null || user.getLoginUserName() != null || user.getLockedAt() != null
				|| user.getExpiredAt() != null || user.getRemarks() != null
				|| "Y".equals(user.getSpecifics().get("hirdb.OS_AUTH")))
			throw new UnsupportedOperationException("HiRDB account options are not supported");
		if (!user.getName().matches("[A-Za-z][A-Za-z0-9]{0,29}")
				|| !user.getPassword().matches("[A-Za-z][A-Za-z0-9]{0,29}"))
			throw new IllegalArgumentException(
					"HiRDB account name/password require 1..30 ASCII letters/digits, beginning with a letter");
		var b = createSqlBuilder();
		b._add(user.isAdmin() ? "GRANT DBA TO " : "GRANT CONNECT TO ").name(user)._add(" IDENTIFIED BY ")._add("\"")
				._add(user.getPassword().replace("\"", "\"\""))._add("\"");
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, b, SqlType.CREATE, user);
		return result;
	}
}
