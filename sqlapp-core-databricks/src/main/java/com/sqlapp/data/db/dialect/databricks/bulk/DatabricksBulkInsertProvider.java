/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.bulk;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.databricks.Databricks;
import com.sqlapp.jdbc.bulk.*;

/**
 * Uses the shared exact JDBC batch path without promising multi-statement
 * atomicity.
 */
public class DatabricksBulkInsertProvider implements BulkInsertProvider {
	@Override
	public boolean supports(Dialect d) {
		return d instanceof Databricks;
	}

	@Override
	public BulkInsertExecutor create(Dialect d) {
		return new JdbcBatchBulkInsertExecutor(d) {
			@Override
			public boolean supportsCallerTransactionAtomicity() {
				return false;
			}
		};
	}
}
