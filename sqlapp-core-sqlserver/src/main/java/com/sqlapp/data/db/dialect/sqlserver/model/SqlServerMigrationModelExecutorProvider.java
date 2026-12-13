/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlserver.SqlServer2000;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** Runtime preflight enforces the SQL Server 2016+ Transform feature gate. */
public final class SqlServerMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof SqlServer2000 && dialect.getProductName().equalsIgnoreCase("Microsoft SQL Server");
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new SqlServerMigrationModelExecutor(dialect);
	}
}
