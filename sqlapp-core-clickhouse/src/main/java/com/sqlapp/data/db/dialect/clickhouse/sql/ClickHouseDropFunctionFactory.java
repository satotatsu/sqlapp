/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Function;

public class ClickHouseDropFunctionFactory extends SimpleSqlFactory<Function, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Function function) {
		return List.of(createOperation(createSqlBuilder()._add("DROP FUNCTION ").name(function.getName()).toString(),
				SqlType.DROP, function));
	}
}
