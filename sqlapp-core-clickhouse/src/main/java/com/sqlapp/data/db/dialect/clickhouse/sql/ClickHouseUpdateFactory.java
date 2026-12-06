/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractUpdateFactory;
import com.sqlapp.data.db.sql.SqlSignature;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;

/**
 * Synchronous MergeTree mutation; never promises transaction rollback or a row
 * count.
 */
public class ClickHouseUpdateFactory extends AbstractUpdateFactory<ClickHouseSqlBuilder> {
	@Override
	protected SqlType getSqlType() {
		return SqlType.UPDATE;
	}

	@Override
	protected void addUpdateTable(Table table, SqlSignature signature, ClickHouseSqlBuilder builder) {
		requireMutationEngine(table);
		builder._add("ALTER TABLE ").name(table, getOptions().isDecorateSchemaName())._add(" UPDATE ");
		var keys = signature.getSelectedColumnsHolder().getKeyColumns();
		boolean first = true;
		for (var column : table.getColumns()) {
			if (keys.contains(column) || !isUpdateable(column))
				continue;
			if ("true".equals(column.getSpecifics().get("clickhouse.sorting_key"))
					|| "true".equals(column.getSpecifics().get("clickhouse.partition_key")))
				throw new IllegalArgumentException(
						"ClickHouse mutation cannot update sorting/partition key column: " + column.getName());
			String value = getValueDefinitionForUpdate(column);
			if (value == null)
				continue;
			if (!first)
				builder._add(", ");
			builder.name(column)._add(" = ")._add(value);
			first = false;
		}
		if (first)
			throw new IllegalArgumentException("No updatable non-key ClickHouse columns: " + table.getName());
		addKeyColumnsCondition(table, signature, null, builder);
		addLockVersionColumnCondition(table, builder);
		builder._add(" SETTINGS mutations_sync = 2");
	}

	static void requireMutationEngine(Table table) {
		String engine = table.getSpecifics().get("clickhouse.engine");
		if (engine != null && !engine.contains("MergeTree"))
			throw new UnsupportedOperationException("ClickHouse mutations require a MergeTree engine: " + engine);
	}
}
