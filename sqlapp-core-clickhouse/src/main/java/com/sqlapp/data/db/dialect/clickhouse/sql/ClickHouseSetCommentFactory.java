/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.Column;

public class ClickHouseSetCommentFactory extends SimpleSqlFactory<DbCommonObject<?>, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(DbCommonObject<?> object) {
		var builder = createSqlBuilder()._add("ALTER TABLE ");
		if (object instanceof Column column) {
			if (column.getTableName() == null)
				throw new IllegalArgumentException("Column comment requires table identity");
			Table table = new Table(column.getTableName()).setSchemaName(column.getSchemaName());
			builder.name(table, getOptions().isDecorateSchemaName())._add(" COMMENT COLUMN ").name(column).space()
					.sqlChar(column.getRemarks() == null ? "" : column.getRemarks());
		} else if (object instanceof Table table) {
			builder.name(table, getOptions().isDecorateSchemaName())._add(" MODIFY COMMENT ")
					.sqlChar(table.getRemarks() == null ? "" : table.getRemarks());
		} else
			throw new UnsupportedOperationException("Unsupported ClickHouse comment target");
		return List.of(createOperation(builder.toString(), SqlType.SET_COMMENT, object));
	}
}
