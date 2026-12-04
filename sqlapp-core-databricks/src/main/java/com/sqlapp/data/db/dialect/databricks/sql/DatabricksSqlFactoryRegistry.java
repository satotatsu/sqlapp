/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;

/**
 * Explicit supported operations; unavailable operations fail before execution.
 */
public class DatabricksSqlFactoryRegistry extends SimpleSqlFactoryRegistry {
	public DatabricksSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		registerSqlFactory(Function.class, SqlType.CREATE, DatabricksCreateFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.ALTER, DatabricksAlterFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.DROP, DatabricksDropFunctionFactory.class);
		registerSqlFactory(Mview.class, SqlType.CREATE, DatabricksCreateMviewFactory.class);
		registerSqlFactory(Mview.class, SqlType.DROP, DatabricksDropMviewFactory.class);
		registerSqlFactory(Schema.class, SqlType.CREATE, DatabricksCreateSchemaFactory.class);
		registerSqlFactory(Schema.class, SqlType.ALTER, DatabricksAlterSchemaFactory.class);
		registerSqlFactory(Schema.class, SqlType.DROP, DatabricksDropSchemaFactory.class);
		registerSqlFactory(Catalog.class, SqlType.CREATE, DatabricksCreateCatalogFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE, DatabricksCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, DatabricksMergeFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE_TABLE, DatabricksMergeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.UPDATE, UpdateFactory.class);
		registerSqlFactory(Table.class, SqlType.DELETE, DeleteFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, DatabricksAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, DropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE, TruncateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT, SelectFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT_TABLE, SelectTableFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT_BY_ROWS, SelectByRowsFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT_FOR_APP, DatabricksSelectForAppFactory.class);
		registerSqlFactory(Table.class, SqlType.ANALYZE, DatabricksAnalyzeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.INSERT, DatabricksInsertFactory.class);
		registerSqlFactory(Table.class, SqlType.INSERT_ROWS, DatabricksInsertRowsFactory.class);
		registerRowSqlFactory(SqlType.INSERT, DatabricksRowFactories.Insert.class);
		registerRowSqlFactory(SqlType.UPDATE, DatabricksRowFactories.Update.class);
		registerRowSqlFactory(SqlType.DELETE, DatabricksRowFactories.Delete.class);
		registerSqlFactory(View.class, SqlType.CREATE, DatabricksCreateViewFactory.class);
		registerSqlFactory(View.class, SqlType.ALTER, DatabricksAlterViewFactory.class);
		registerSqlFactory(View.class, SqlType.DROP, DropViewFactory.class);
		for (Class<?> type : java.util.List.<Class<?>>of(Table.class, View.class, Column.class, Schema.class,
				Catalog.class))
			registerSqlFactory(type, SqlType.SET_COMMENT, DatabricksSetCommentFactory.class);
		for (Class<?> type : java.util.List.<Class<?>>of(CheckConstraint.class, UniqueConstraint.class,
				ForeignKeyConstraint.class)) {
			registerSqlFactory(type, SqlType.CREATE, DatabricksCreateConstraintFactory.class);
			registerSqlFactory(type, SqlType.DROP, DatabricksDropConstraintFactory.class);
		}
	}

	@Override
	protected void initializeAllStateSqls() {
		super.initializeAllStateSqls();
		registerSqlFactory(Row.class, State.Modified, SqlType.UPDATE);
		registerSqlFactory(Function.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(View.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(Schema.class, State.Modified, SqlType.ALTER);
	}

	@Override
	public <T, U extends SqlFactory<?>> U getSqlFactory(T object, State state) {
		// Collections are not DbObject instances; the shared state lookup only handles
		// objects.
		if (object instanceof RowCollection) {
			SqlType type = switch (state) {
			case Added -> SqlType.INSERT;
			case Modified -> SqlType.UPDATE;
			case Deleted -> SqlType.DELETE;
			default -> throw unsupported(object, state);
			};
			return getSqlFactory(object, type);
		}
		return super.getSqlFactory(object, state);
	}

	@Override
	protected void registerDropSqlFactories() {
		// Do not derive SQL support from supplemental metadata.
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
		return new UnsupportedOperationException("Databricks does not support automatic " + operation + " for "
				+ object.getClass().getSimpleName() + "; use explicit reviewed Databricks SQL when required");
	}
}
