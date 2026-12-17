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

/** Generates native table GRANT with strict option validation. */
public class HiRDBGrantFactory extends SimpleSqlFactory<ObjectPrivilege, AbstractSqlBuilder<?>> {
	/** Creates the SQL factory. */
	public HiRDBGrantFactory() {
	}

	/**
	 * Selects the native privilege operation.
	 * 
	 * @return whether to emit REVOKE
	 */
	protected boolean revoke() {
		return false;
	}

	@Override
	public List<SqlOperation> createSql(ObjectPrivilege privilege) {
		if ("RDAREA".equals(privilege.getPrivilege())) {
			if (privilege.getObjectName() == null || privilege.getObjectName().isBlank()
					|| privilege.getGranteeName() == null || privilege.getGranteeName().isBlank())
				throw new IllegalArgumentException("RD-area privilege requires area and grantee");
			if (privilege.getSchemaName() != null || privilege.isGrantable() || privilege.isHierachy()
					|| privilege.getSpecificName() != null
					|| privilege.getState() != null && privilege.getState() != PrivilegeState.Grant)
				throw new UnsupportedOperationException(
						"HiRDB RD-area rights have no schema, delegation, hierarchy or deny");
			var b = createSqlBuilder();
			b._add(revoke() ? "REVOKE RDAREA " : "GRANT RDAREA ").name(privilege.getObjectName())
					._add(revoke() ? " FROM " : " TO ");
			if ("PUBLIC".equals(privilege.getGranteeName()))
				b._add("PUBLIC");
			else
				b.name(privilege.getGranteeName());
			List<SqlOperation> result = new ArrayList<>();
			addSql(result, b, revoke() ? SqlType.REVOKE : SqlType.GRANT, privilege);
			return result;
		}
		if (privilege.getSchemaName() == null || privilege.getObjectName() == null || privilege.getGranteeName() == null
				|| privilege.getPrivilege() == null || privilege.getSchemaName().isBlank()
				|| privilege.getObjectName().isBlank() || privilege.getGranteeName().isBlank())
			throw new IllegalArgumentException("HiRDB table privilege requires schema, object and grantee");
		if (!Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "ALL").contains(privilege.getPrivilege())
				|| privilege.isGrantable() || privilege.isHierachy() || privilege.getSpecificName() != null
				|| privilege.getState() != null && privilege.getState() != PrivilegeState.Grant)
			throw new UnsupportedOperationException(
					"HiRDB table privileges support SELECT/INSERT/UPDATE/DELETE/ALL without GRANT OPTION, hierarchy, specific-name or deny options");
		var builder = createSqlBuilder();
		builder._add(revoke() ? "REVOKE " : "GRANT ")._add(privilege.getPrivilege())._add(" ON ")
				.name(privilege.getSchemaName())._add(".").name(privilege.getObjectName())
				._add(revoke() ? " FROM " : " TO ");
		if ("PUBLIC".equals(privilege.getGranteeName()))
			builder._add("PUBLIC");
		else
			builder.name(privilege.getGranteeName());
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, revoke() ? SqlType.REVOKE : SqlType.GRANT, privilege);
		return result;
	}
}
