/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractTruncateTemporaryTableFactory;
import com.sqlapp.data.schemas.Table;

/** Explicit TEMPORARY prevents fallback to a same-name persistent table. */
public class ClickHouseTruncateTemporaryTableFactory
		extends AbstractTruncateTemporaryTableFactory<ClickHouseSqlBuilder> {
	@Override
	protected void addTruncateTable(Table table, ClickHouseSqlBuilder builder) {
		String prefix = getTableOptions().getTemporaryTableNamePrefix().apply(table);
		String suffix = getTableOptions().getTemporaryTableNameSuffix().apply(table);
		builder._add("TRUNCATE TEMPORARY TABLE ")
				._add(getDialect().getTemporaryTableName(table, prefix, suffix, false));
	}
}
