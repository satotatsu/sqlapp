/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.bulk;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.BulkOption;
import com.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/**
 * JDBC batch INSERT. Completed batches can remain after a later failure; there
 * is no rollback guarantee. Uses the driver's native bindings for all columns.
 */
public class ClickHouseBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	public ClickHouseBulkInsertExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}

	@Override
	public long execute(Connection connection, Table table, BulkOption options) throws SQLException {
		validateOptions(options);
		if (!connection.getAutoCommit())
			throw new SQLException(
					"ClickHouse bulk INSERT requires auto-commit; transaction guarantees are unavailable");
		return super.execute(connection, table, options);
	}

	@Override
	protected void bindValue(PreparedStatement statement, int index, Column column, Object value) throws SQLException {
		new com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseJdbcTypeHandler().setObject(statement, index, value,
				column);
	}
}
