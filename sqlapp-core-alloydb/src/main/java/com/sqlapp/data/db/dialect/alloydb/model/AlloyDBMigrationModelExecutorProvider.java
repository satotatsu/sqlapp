/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.alloydb.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.alloydb.AlloyDB15;
import com.sqlapp.data.db.dialect.alloydb.AlloyDB16;
import com.sqlapp.data.db.dialect.alloydb.AlloyDB17;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** Dedicated provider; ordinary PostgreSQL and Aurora retain their own identity. */
public class AlloyDBMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override public boolean supports(Dialect dialect) {
		return (dialect instanceof AlloyDB15 || dialect instanceof AlloyDB16 || dialect instanceof AlloyDB17)
				&& "AlloyDB".equalsIgnoreCase(dialect.getProductName());
	}
	@Override public MigrationModelExecutor create(Dialect dialect) { return new AlloyDBMigrationModelExecutor(dialect); }
}
