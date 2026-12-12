/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.h2.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.h2.H2_200;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** Model execution for H2 2.x; H2 1.x metadata support remains unchanged. */
public class H2MigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof H2_200 && "H2".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(final Dialect dialect) {
		return new H2MigrationModelExecutor(dialect);
	}
}
