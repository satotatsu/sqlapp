/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Table;

/** Temporary tables are session-scoped Memory tables. */
public class ClickHouseCreateTemporaryTableFactory extends ClickHouseCreateTableFactory {
	@Override
	public List<SqlOperation> createSql(Table table) {
		Table copy = table.clone();
		if (copy.getDefinition() != null && !copy.getDefinition().isEmpty())
			throw new IllegalArgumentException(
					"Supply modeled columns, not a permanent CREATE definition, for a temporary table");
		copy.setTableType(Table.TableType.Temporary);
		String prefix = getTableOptions().getTemporaryTableNamePrefix().apply(table);
		String suffix = getTableOptions().getTemporaryTableNameSuffix().apply(table);
		copy.setName((prefix == null ? "" : prefix) + table.getName() + (suffix == null ? "" : suffix));
		return super.createSql(copy);
	}
}
