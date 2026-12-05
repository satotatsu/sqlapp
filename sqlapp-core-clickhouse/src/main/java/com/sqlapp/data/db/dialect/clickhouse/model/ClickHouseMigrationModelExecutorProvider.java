/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.clickhouse.ClickHouse;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** ClickHouse model materialization SPI. */
public class ClickHouseMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof ClickHouse;
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new ClickHouseMigrationModelExecutor(dialect);
	}
}
