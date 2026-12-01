/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.InsertRowsFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Table;

/** VALUES inference cannot preserve all native type tags. */
public class ClickHouseInsertRowsFactory extends InsertRowsFactory {
	@Override
	public List<SqlOperation> createSql(Table table) {
		if (table.getColumns().stream().anyMatch(c -> isInsertable(c) && c.getDataType() == DataType.OTHER)) {
			throw new UnsupportedOperationException(
					"ClickHouse INSERT_ROWS cannot preserve native type tags; use INSERT or BulkInsertResolver for native complex columns");
		}
		return super.createSql(table);
	}
}
