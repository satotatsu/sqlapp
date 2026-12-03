/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.InsertRowsFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypes;

/**
 * Shared SELECT/UNION ALL row expansion preserves each column's native reader
 * expression.
 */
public class ClickHouseInsertRowsFactory extends InsertRowsFactory {
	@Override
	public List<SqlOperation> createSql(Table table) {
		var columns = table.getColumns().stream().filter(this::isInsertable).toList();
		if (columns.isEmpty())
			throw new IllegalArgumentException("ClickHouse INSERT_ROWS requires writable columns: " + table.getName());
		for (var column : columns) {
			if (column.getDataType() != DataType.OTHER)
				continue;
			if (getDialect().supportsValues())
				throw new UnsupportedOperationException(
						"Native ClickHouse INSERT_ROWS requires SELECT/UNION ALL expansion; VALUES can change native type tags");
			if (column.getDataTypeName() == null || column.getDataTypeName().isBlank())
				throw new IllegalArgumentException(
						"ClickHouse INSERT_ROWS requires an exact native dataTypeName for OTHER column: "
								+ column.getName());
			ClickHouseTypes.validate(column.getDataTypeName());
		}
		return super.createSql(table);
	}
}
