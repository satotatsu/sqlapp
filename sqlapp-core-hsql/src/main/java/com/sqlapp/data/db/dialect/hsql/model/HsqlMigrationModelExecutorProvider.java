/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.hsql.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.hsql.Hsql2_4_0;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/**
 * Connection preflight enforces the Transform feature minimum of HSQLDB 2.7.
 */
public class HsqlMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Hsql2_4_0 && "HSQL".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new HsqlMigrationModelExecutor(dialect);
	}
}
