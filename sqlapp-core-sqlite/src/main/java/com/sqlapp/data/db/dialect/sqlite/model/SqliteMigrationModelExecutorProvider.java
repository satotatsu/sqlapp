/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlite.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlite.Sqlite;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** The executor enforces its SQLite 3.37+ feature minimum on the connection. */
public final class SqliteMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Sqlite && "SQLite".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new SqliteMigrationModelExecutor(dialect);
	}
}
