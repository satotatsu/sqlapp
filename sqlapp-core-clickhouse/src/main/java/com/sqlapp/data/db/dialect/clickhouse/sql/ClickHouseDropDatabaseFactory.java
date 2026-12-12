/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Schema;

public class ClickHouseDropDatabaseFactory extends SimpleSqlFactory<Schema, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Schema schema) {
		var builder = createSqlBuilder()._add("DROP DATABASE ").name(schema.getName());
		return List.of(createOperation(builder.toString(), SqlType.DROP, schema));
	}
}
