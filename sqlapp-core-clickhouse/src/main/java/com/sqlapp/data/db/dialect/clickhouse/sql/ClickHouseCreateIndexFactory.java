/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.Table;

public class ClickHouseCreateIndexFactory extends SimpleSqlFactory<Index, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Index index) {
		if (index.getTableName() == null)
			throw new IllegalArgumentException("Skipping index requires a table: " + index.getName());
		var builder = createSqlBuilder()._add("ALTER TABLE ")
				.name(new Table(index.getTableName()).setSchemaName(index.getSchemaName()),
						getOptions().isDecorateSchemaName())
				._add(" ADD ");
		ClickHouseIndexSql.definition(index, builder);
		return List.of(createOperation(builder.toString(), SqlType.CREATE, index));
	}
}
