/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sybase.
 *
 * sqlapp-core-sybase is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sybase is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sybase.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sybase.sql;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;

public class SybaseSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public SybaseSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.MERGE, SybaseMergeFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.Trigger.class, SqlType.CREATE, SybaseCreateDefinitionFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.Procedure.class, SqlType.CREATE,
				SybaseCreateDefinitionFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.Function.class, SqlType.CREATE, SybaseCreateDefinitionFactory.class);
		// Table
		registerSqlFactory(Table.class, SqlType.CREATE, SybaseCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, SybaseAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, SybaseCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, SybaseTruncateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, SybaseLockTableFactory.class);
		registerSqlFactory(Table.class, SqlType.IDENTITY_ON, SybaseIdentityOnFactory.class);
		registerSqlFactory(Table.class, SqlType.IDENTITY_OFF, SybaseIdentityOffFactory.class);
	}
}
