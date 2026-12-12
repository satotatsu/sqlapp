/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.aurora.mysql.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql80;
import com.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql84;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** Separate provider to keep ordinary MySQL and Aurora product resolution distinct. */
public class AuroraMySqlMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override public boolean supports(Dialect dialect) {
		return (dialect instanceof AuroraMySql80 || dialect instanceof AuroraMySql84)
				&& "Aurora MySQL".equalsIgnoreCase(dialect.getProductName());
	}
	@Override public MigrationModelExecutor create(Dialect dialect) { return new AuroraMySqlMigrationModelExecutor(dialect); }
}
