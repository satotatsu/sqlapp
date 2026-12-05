/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.bulk;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.databricks.Databricks;
import com.sqlapp.jdbc.bulk.*;

/** Resolves the Delta staging-table MERGE executor through the common API. */
public class DatabricksBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Databricks;
	}

	@Override
	public BulkUpsertExecutor create(Dialect dialect) {
		return new DatabricksBulkUpsertExecutor(dialect);
	}
}
