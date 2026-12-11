/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mariadb.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.mariadb.Mariadb10_50;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** Enabled only for the explicitly supported MariaDB version family. */
public class MariadbMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override public boolean supports(Dialect dialect) {
		return dialect instanceof Mariadb10_50 && "MariaDB".equalsIgnoreCase(dialect.getProductName());
	}
	@Override public MigrationModelExecutor create(Dialect dialect) { return new MariadbMigrationModelExecutor(dialect); }
}
