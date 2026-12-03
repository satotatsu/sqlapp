/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import com.sqlapp.data.schemas.Projection;
import com.sqlapp.data.schemas.Table;

public class ClickHouseCreateProjectionFactory
		extends AbstractCreateNamedObjectFactory<Projection, ClickHouseSqlBuilder> {
	@Override
	protected void addCreateObject(Projection projection, ClickHouseSqlBuilder builder) {
		if (projection.getDefinition() != null && !projection.getDefinition().isEmpty()) {
			builder._add(String.join("\n", projection.getDefinition()));
			return;
		}
		if (projection.getTableName() == null || projection.getStatement() == null
				|| projection.getStatement().isEmpty() || String.join("\n", projection.getStatement()).isBlank())
			throw new IllegalArgumentException(
					"ClickHouse projection requires source table and SELECT statement: " + projection.getName());
		String schema = projection.getTableSchemaName() == null ? projection.getSchemaName()
				: projection.getTableSchemaName();
		builder._add("ALTER TABLE ")
				.name(new Table(projection.getTableName()).setSchemaName(schema), getOptions().isDecorateSchemaName())
				._add(" ADD PROJECTION ");
		// Stored full table DDL already embeds projections. IF NOT EXISTS keeps
		// schema-wide CREATE from trying to recreate the same physical object.
		if (getOptions().isCreateIfNotExists())
			builder._add("IF NOT EXISTS ");
		builder.name(projection.getSpecifics().getOrDefault("clickhouse.name", projection.getName()))._add(" (")
				._add(String.join("\n", projection.getStatement()))._add(")");
	}
}
