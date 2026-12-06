package com.sqlapp.data.db.dialect.hsql.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.hsql.util.HsqlSqlBuilder;
import com.sqlapp.data.db.sql.AbstractSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;

/**
 * Explicit checkpoint of the connected database, with no per-object target.
 * HSQLDB commits the executing session's current transaction when this SQL
 * runs.
 */
public class HsqlCheckpointFactory extends AbstractSqlFactory<Object, HsqlSqlBuilder> {
	@Override
	public List<SqlOperation> createSql() {
		return List.of(new SqlOperation("CHECKPOINT", SqlType.CHECKPOINT));
	}

	@Override
	public List<SqlOperation> createSql(Object target) {
		throw new IllegalArgumentException(
				"CHECKPOINT targets the connected database; use createSqlRequired(CHECKPOINT).");
	}
}
