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

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.State;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.data.schemas.View;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.data.schemas.Procedure;
import com.sqlapp.data.schemas.Function;
import com.sqlapp.data.schemas.Trigger;
import com.sqlapp.data.schemas.Type;

/**
 * Conservative factory set: unsupported operations fail instead of emitting
 * generic vendor SQL.
 */
public class HiRDBSqlFactoryRegistry extends SimpleSqlFactoryRegistry {
	/**
	 * Creates this HiRDB component.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
		getOptions().setCreateIfNotExists(false);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.CREATE, HiRDBCreateTableFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.GRANT, HiRDBGrantFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.REVOKE, HiRDBRevokeFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, HiRDBCreateIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.DROP, HiRDBDropIndexFactory.class);
		registerSqlFactory(View.class, SqlType.CREATE, HiRDBCreateViewFactory.class);
        registerSqlFactory(View.class, SqlType.DROP, HiRDBDropViewFactory.class);
		registerSqlFactory(Table.class, SqlType.SET_COMMENT, HiRDBSetCommentFactory.class);
		registerSqlFactory(Column.class, SqlType.SET_COMMENT, HiRDBSetCommentFactory.class);
		for (Class<?> type : new Class<?>[] { Table.class, Schema.class, Catalog.class }) {
			registerSqlFactory(type, SqlType.ALTER, HiRDBUnsupportedSqlFactory.class);
		}
		registerSqlFactory(Table.class, SqlType.TRUNCATE, HiRDBUnsupportedSqlFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, HiRDBUnsupportedSqlFactory.class);
		registerSqlFactory(Schema.class, SqlType.CREATE, HiRDBUnsupportedSqlFactory.class);
		registerSqlFactory(Catalog.class, SqlType.CREATE, HiRDBUnsupportedSqlFactory.class);
		for (Class<?> type : new Class<?>[] { UniqueConstraint.class, ForeignKeyConstraint.class,
				CheckConstraint.class }) {
			registerSqlFactory(type, SqlType.CREATE, HiRDBUnsupportedSqlFactory.class);
			registerSqlFactory(type, SqlType.DROP, HiRDBUnsupportedSqlFactory.class);
		}
		registerSqlFactory(UniqueConstraint.class, SqlType.CREATE, HiRDBCreatePrimaryKeyFactory.class);
		registerSqlFactory(UniqueConstraint.class, SqlType.DROP, HiRDBDropPrimaryKeyFactory.class);
		registerSqlFactory(CheckConstraint.class, SqlType.CREATE, HiRDBCreateCheckConstraintFactory.class);
		registerSqlFactory(ForeignKeyConstraint.class, SqlType.CREATE, HiRDBCreateForeignKeyFactory.class);
		registerSqlFactory(Schema.class, SqlType.DROP, HiRDBUnsupportedSqlFactory.class);
		registerSqlFactory(Catalog.class, SqlType.DROP, HiRDBUnsupportedSqlFactory.class);
		registerSqlFactory(Schema.class, SqlType.CREATE, HiRDBSchemaFactory.class);
		registerSqlFactory(Schema.class, SqlType.DROP, HiRDBDropSchemaFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE, HiRDBPurgeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, HiRDBAlterTableFactory.class);
		registerSqlFactory(Sequence.class, SqlType.CREATE, HiRDBCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, HiRDBUnsupportedSqlFactory.class);
		for (Class<?> type : new Class<?>[] { Procedure.class, Function.class, Trigger.class, Type.class }) {
			registerSqlFactory(type, SqlType.CREATE, HiRDBDefinitionFactory.class);
			registerSqlFactory(type, SqlType.ALTER, HiRDBUnsupportedSqlFactory.class);
		}
		for (Class<?> type : new Class<?>[] { Sequence.class, Procedure.class, Function.class, Trigger.class,
				Type.class })
			registerSqlFactory(type, SqlType.DROP, HiRDBDropObjectFactory.class);
		registerSqlFactory(Type.class, SqlType.CREATE, HiRDBCreateTypeFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.User.class, SqlType.CREATE, HiRDBCreateUserFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.User.class, SqlType.DROP, HiRDBDropUserFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.UserPrivilege.class, SqlType.GRANT, HiRDBUserGrantFactory.class);
		registerSqlFactory(com.sqlapp.data.schemas.UserPrivilege.class, SqlType.REVOKE, HiRDBUserRevokeFactory.class);
	}

	@Override
	protected <T, U extends com.sqlapp.data.db.sql.SqlFactory<?>> U handleUnknownSqlFactory(T obj, SqlType type) {
		throw new UnsupportedOperationException(
				"HiRDB SQL is not implemented: " + type + " on " + obj.getClass().getSimpleName());
	}

	@Override
	protected <U extends com.sqlapp.data.db.sql.SqlFactory<?>> U handleUnknownSqlFactory(DbObjectDifference difference,
			SqlType type) {
		throw new UnsupportedOperationException("HiRDB difference SQL is not implemented: " + type);
	}

	@Override
	protected <T extends DbCommonObject<?>, U extends com.sqlapp.data.db.sql.SqlFactory<T>> U handleUnknownSqlFactory(
			DbObjectDifference difference) {
		throw new UnsupportedOperationException("HiRDB difference SQL is not implemented");
	}

	@Override
	protected <T, U extends com.sqlapp.data.db.sql.SqlFactory<?>> U handleUnknownOperation(T obj, State state) {
		throw new UnsupportedOperationException("HiRDB state SQL is not implemented: " + state);
	}
}
