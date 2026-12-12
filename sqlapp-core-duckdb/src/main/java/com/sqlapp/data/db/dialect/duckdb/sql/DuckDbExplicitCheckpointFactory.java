package com.sqlapp.data.db.dialect.duckdb.sql;

import java.util.List;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;

/**
 * Explicit checkpoint; the historical Catalog/DEFRAG registration remains
 * unchanged.
 */
public class DuckDbExplicitCheckpointFactory extends DuckDbCheckpointFactory {
	@Override
	protected SqlType getSqlType() {
		return SqlType.CHECKPOINT;
	}

	@Override
	public List<SqlOperation> createSql() {
		return List.of(new SqlOperation("CHECKPOINT", SqlType.CHECKPOINT));
	}
}
