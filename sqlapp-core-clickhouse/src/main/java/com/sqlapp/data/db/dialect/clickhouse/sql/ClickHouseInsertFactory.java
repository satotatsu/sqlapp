/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractInsertFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;

/**
 * SELECT preserves native result types; VALUES would infer away small Variant
 * tags.
 */
public class ClickHouseInsertFactory extends AbstractInsertFactory<ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Table table) {
		if (table.getColumns().stream().noneMatch(c -> c.getDataType() == DataType.OTHER))
			return super.createSql(table);
		var builder = createSqlBuilder();
		var signature = createSqlSignature(table);
		var columns = table.getColumns().stream().filter(this::isInsertable).toList();
		if (columns.isEmpty())
			throw new IllegalArgumentException("ClickHouse INSERT requires writable columns: " + table.getName());
		builder._add("INSERT INTO ").name(table, getOptions().isDecorateSchemaName()).space()
				.brackets(() -> builder.names(columns));
		builder.lineBreak()._add("SELECT ");
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0)
				builder._add(", ");
			builder._add(getValueDefinitionForInsert(columns.get(i), signature));
		}
		return List.of(createOperation(builder.toString(), SqlType.INSERT, table));
	}
}
