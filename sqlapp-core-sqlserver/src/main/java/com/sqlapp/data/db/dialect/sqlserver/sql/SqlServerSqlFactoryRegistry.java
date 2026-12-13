/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sqlserver.sql;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.Table;

public class SqlServerSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public SqlServerSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(com.sqlapp.data.schemas.UniqueConstraint.class, SqlType.CREATE,
				SqlServerCreateUniqueConstraintFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.CheckConstraint.class, SqlType.VALIDATE_CONSTRAINT,
				SqlServerValidateConstraintFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.ForeignKeyConstraint.class, SqlType.VALIDATE_CONSTRAINT,
				SqlServerValidateConstraintFactory.class);
		registerSqlFactory(SqlType.CHECKPOINT, SqlServerCheckpointFactory.class);
		// Table
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, SqlServer2005CreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, SqlServer2005TruncateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, SqlServerLockTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, SqlServer2005DropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.IDENTITY_ON, SqlServerIdentityOnFactory.class);
		registerSqlFactory(Table.class, SqlType.IDENTITY_OFF, SqlServerIdentityOffFactory.class);
		// Index
		registerSqlFactory(Index.class, SqlType.CREATE, SqlServerCreateIndexFactory.class);
	}

	@Override
	protected com.sqlapp.data.db.sql.SqlFactory<?> createReplaceDefinitionSqlFactory() {
		final var sqlFactory = new SqlServerReplaceDefinitionSqlFactory();
		initialize(sqlFactory);
		return sqlFactory;
	}
}
