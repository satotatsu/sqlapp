package com.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.sql.AbstractSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;

/**
 * Server-wide checkpoint; no per-catalog target or implicit transaction
 * changes.
 */
public class PostgresCheckpointFactory extends AbstractSqlFactory<Object, PostgresSqlBuilder> {
	@Override
	public List<SqlOperation> createSql() {
		return List.of(new SqlOperation("CHECKPOINT", SqlType.CHECKPOINT));
	}

	@Override
	public List<SqlOperation> createSql(Object target) {
		throw new IllegalArgumentException(
				"PostgreSQL CHECKPOINT has no per-object target; use createSqlRequired(CHECKPOINT).");
	}
}
