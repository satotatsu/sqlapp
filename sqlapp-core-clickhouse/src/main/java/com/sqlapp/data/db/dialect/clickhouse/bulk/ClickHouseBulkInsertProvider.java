/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.bulk;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.clickhouse.ClickHouse;
import com.sqlapp.jdbc.bulk.BulkInsertExecutor;
import com.sqlapp.jdbc.bulk.BulkInsertProvider;

public class ClickHouseBulkInsertProvider implements BulkInsertProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof ClickHouse;
	}

	@Override
	public BulkInsertExecutor create(Dialect dialect) {
		return new ClickHouseBulkInsertExecutor(dialect);
	}
}
