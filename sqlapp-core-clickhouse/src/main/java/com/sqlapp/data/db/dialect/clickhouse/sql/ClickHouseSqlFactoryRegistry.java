/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;

/**
 * Explicit supported operations; unavailable operations fail before execution.
 */
public class ClickHouseSqlFactoryRegistry extends SimpleSqlFactoryRegistry {
	public ClickHouseSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllStateSqls() {
		super.initializeAllStateSqls();
		registerSqlFactory(View.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(Mview.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(Index.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(Projection.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(Schema.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(Function.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(Function.class, State.Unchanged, SqlType.ALTER);
		registerSqlFactory(Schema.class, State.Unchanged, SqlType.ALTER);
	}

	@Override
	protected void initializeAllSqls() {
		registerSqlFactory(Table.class, SqlType.CREATE, ClickHouseCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, ClickHouseAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, ClickHouseCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, ClickHouseTruncateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, DropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE, TruncateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT, SelectFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT_TABLE, SelectTableFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT_FOR_APP, ClickHouseSelectForAppFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT_BY_ROWS, SelectByRowsFactory.class);
		registerSqlFactory(Table.class, SqlType.INSERT, ClickHouseInsertFactory.class);
		registerSqlFactory(Table.class, SqlType.INSERT_ROWS, ClickHouseInsertRowsFactory.class);
		registerSqlFactory(Table.class, SqlType.UPDATE, ClickHouseUpdateFactory.class);
		registerSqlFactory(Table.class, SqlType.DELETE, ClickHouseDeleteFactory.class);
		registerSqlFactory(Table.class, SqlType.SET_COMMENT, ClickHouseSetCommentFactory.class);
		registerSqlFactory(Column.class, SqlType.SET_COMMENT, ClickHouseSetCommentFactory.class);
		registerSqlFactory(CheckConstraint.class, SqlType.CREATE, CreateCheckConstraintFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, ClickHouseCreateIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.ALTER, ClickHouseAlterIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.DROP, ClickHouseDropIndexFactory.class);
		registerSqlFactory(Projection.class, SqlType.CREATE, ClickHouseCreateProjectionFactory.class);
		registerSqlFactory(Projection.class, SqlType.ALTER, ClickHouseAlterProjectionFactory.class);
		registerSqlFactory(Projection.class, SqlType.DROP, ClickHouseDropProjectionFactory.class);
		registerSqlFactory(Schema.class, SqlType.CREATE, ClickHouseCreateDatabaseFactory.class);
		registerSqlFactory(Schema.class, SqlType.ALTER, ClickHouseAlterSchemaFactory.class);
		registerSqlFactory(Catalog.class, SqlType.CREATE, CreateCatalogFactory.class);
		registerSqlFactory(Schema.class, SqlType.DROP, ClickHouseDropDatabaseFactory.class);
		registerSqlFactory(View.class, SqlType.CREATE, CreateViewFactory.class);
		registerSqlFactory(View.class, SqlType.ALTER, ClickHouseAlterViewFactory.class);
		registerSqlFactory(View.class, SqlType.SET_COMMENT, ClickHouseSetCommentFactory.class);
		registerSqlFactory(View.class, SqlType.DROP, DropViewFactory.class);
		registerSqlFactory(Mview.class, SqlType.CREATE, ClickHouseCreateMviewFactory.class);
		registerSqlFactory(Mview.class, SqlType.ALTER, ClickHouseAlterViewFactory.class);
		registerSqlFactory(Mview.class, SqlType.SET_COMMENT, ClickHouseSetCommentFactory.class);
		registerSqlFactory(Mview.class, SqlType.DROP, DropTableFactory.class);
		registerSqlFactory(Function.class, SqlType.CREATE, ClickHouseCreateFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.ALTER, ClickHouseAlterFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.DROP, ClickHouseDropFunctionFactory.class);
		registerSqlFactory(Table.class, SqlType.OPTIMIZE, ClickHouseOptimizeTableFactory.class);
	}

	@Override
	protected void registerDropSqlFactories() {
		// Do not derive SQL support from supplemental metadata or synthetic catalogs.
	}

	@Override
	public SqlFactory<?> getSqlFactory(SqlType type) {
		SqlFactory<?> factory = super.getSqlFactory(type);
		if (factory instanceof EmptySqlFactory<?>)
			throw unsupported(type, type);
		return factory;
	}

	@Override
	protected <T, U extends SqlFactory<?>> U handleUnknownSqlFactory(T object, SqlType type) {
		throw unsupported(object, type);
	}

	@Override
	protected <U extends SqlFactory<?>> U handleUnknownSqlFactory(DbObjectDifference difference, SqlType type) {
		throw unsupported(difference, type);
	}

	@Override
	protected <T, U extends SqlFactory<?>> U handleUnknownOperation(T object, State state) {
		throw unsupported(object, state);
	}

	private UnsupportedOperationException unsupported(Object object, Object operation) {
		return new UnsupportedOperationException("ClickHouse does not support automatic " + operation + " for "
				+ object.getClass().getSimpleName() + "; use explicit reviewed ClickHouse SQL when required");
	}
}
