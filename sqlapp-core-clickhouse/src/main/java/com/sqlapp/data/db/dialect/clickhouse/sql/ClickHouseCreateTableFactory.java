/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractCreateTableFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;

/**
 * Complete read DDL takes precedence. New tables default to MergeTree ORDER BY
 * tuple().
 */
public class ClickHouseCreateTableFactory extends AbstractCreateTableFactory<ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(final Table table) {
		if (table.getDefinition() != null && !table.getDefinition().isEmpty())
			return List.of(
					createOperation(String.join(System.lineSeparator(), table.getDefinition()), SqlType.CREATE, table));
		if (table.getColumns().isEmpty())
			throw new IllegalArgumentException("ClickHouse table requires columns: " + table.getName());
		if (table.getConstraints().stream().anyMatch(c -> !(c instanceof com.sqlapp.data.schemas.CheckConstraint)))
			throw new IllegalArgumentException(
					"ClickHouse primary keys do not enforce uniqueness; supply a native definition or clickhouse.order_by instead of relational constraints/indexes: "
							+ table.getName());
		if (table.getPartitioning() != null)
			throw new IllegalArgumentException(
					"Use clickhouse.partition_by for ClickHouse partition expressions: " + table.getName());
		return super.createSql(table);
	}

	@Override
	protected void addIndexDefinitions(Table table, ClickHouseSqlBuilder builder) {
		for (var index : table.getIndexes()) {
			builder.lineBreak()._add(", ");
			ClickHouseIndexSql.definition(index, builder);
		}
	}

	@Override
	protected void addIndexDefinitions(Table table, List<SqlOperation> operations) {
		// Indexes are already part of CREATE TABLE, including saved full definitions.
	}

	@Override
	protected void addCreateObject(final Table table, final ClickHouseSqlBuilder builder) {
		builder.create();
		if (table.getTableType() == Table.TableType.Temporary)
			builder.space()._add("TEMPORARY");
		builder.table().ifNotExists(getOptions().isCreateIfNotExists()).space().name(table,
				table.getTableType() != Table.TableType.Temporary && getOptions().isDecorateSchemaName());
	}

	@Override
	protected void addOption(final Table table, final ClickHouseSqlBuilder builder) {
		boolean temporary = table.getTableType() == Table.TableType.Temporary;
		String engine = table.getSpecifics().getOrDefault("clickhouse.engine", temporary ? "Memory" : "MergeTree");
		builder.lineBreak()._add("ENGINE = ")._add(engine);
		String partition = table.getSpecifics().getOrDefault("clickhouse.partition_by",
				table.getSpecifics().get("clickhouse.partition_key"));
		String order = table.getSpecifics().getOrDefault("clickhouse.order_by",
				table.getSpecifics().get("clickhouse.sorting_key"));
		String primary = table.getSpecifics().get("clickhouse.primary_key");
		if (partition != null && partition.isBlank())
			partition = null;
		if (order != null && order.isBlank())
			order = null;
		if (primary != null && primary.isBlank())
			primary = null;
		if (temporary && !engine.equals("Memory"))
			throw new IllegalArgumentException("Temporary ClickHouse tables require Memory engine");
		if (partition != null)
			builder.lineBreak()._add("PARTITION BY ")._add(partition);
		if (primary != null)
			builder.lineBreak()._add("PRIMARY KEY ")._add(primary);
		if (order != null || engine.contains("MergeTree"))
			builder.lineBreak()._add("ORDER BY ")._add(order == null ? "tuple()" : order);
		for (String[] option : new String[][] { { "clickhouse.sample_by", "SAMPLE BY" }, { "clickhouse.ttl", "TTL" },
				{ "clickhouse.settings", "SETTINGS" } }) {
			String value = table.getSpecifics().get(option[0]);
			if (value != null)
				builder.lineBreak()._add(option[1]).space()._add(value);
		}
		if (table.getRemarks() != null)
			builder.lineBreak()._add("COMMENT ").sqlChar(table.getRemarks());
	}
}
