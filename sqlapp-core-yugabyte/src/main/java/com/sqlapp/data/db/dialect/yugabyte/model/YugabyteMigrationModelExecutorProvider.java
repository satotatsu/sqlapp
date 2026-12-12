/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.yugabyte.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.yugabyte.Yugabyte15;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** Older PG11 YSQL dialects retain metadata support without Transform. */
public class YugabyteMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Yugabyte15 && "YugabyteDB".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new YugabyteMigrationModelExecutor(dialect);
	}
}
