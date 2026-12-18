/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-hsql.
 *
 * sqlapp-core-hsql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hsql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hsql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.hsql.sql;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.data.schemas.Table;

public class Hsql2SqlFactoryRegistry extends HsqlSqlFactoryRegistry {

	public Hsql2SqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(com.sqlapp.data.schemas.Role.class, SqlType.CREATE, HsqlCreateRoleFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.RoleMember.class, SqlType.CREATE, HsqlGrantRoleMemberFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.RoleMember.class, SqlType.GRANT, HsqlGrantRoleMemberFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.RoleMember.class, SqlType.REVOKE, HsqlRevokeRoleMemberFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, Hsql2LockTableFactory.class);
		registerSqlFactory(Sequence.class, SqlType.SEQUENCE_NEXT_VALUES, Hsql2SequenceNextValuesFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, Hsql2MergeFactory.class);
		// SQLとしてはHsql2MergeRowsFactoryは動くけど、Identityが取れないので使わない
		// registerSqlFactory(Table.class, SqlType.MERGE_ROWS,
		// Hsql2MergeRowsFactory.class);
	}
}