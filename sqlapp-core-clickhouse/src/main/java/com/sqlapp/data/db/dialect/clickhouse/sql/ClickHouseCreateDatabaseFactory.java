/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import com.sqlapp.data.schemas.Schema;

/** Schema objects represent ClickHouse databases. */
public class ClickHouseCreateDatabaseFactory extends AbstractCreateNamedObjectFactory<Schema, ClickHouseSqlBuilder> {
	@Override protected void addCreateObject(Schema schema, ClickHouseSqlBuilder builder) {
		builder._add("CREATE DATABASE ");
		if (getOptions().isCreateIfNotExists()) builder._add("IF NOT EXISTS ");
		builder.name(schema.getName());
		String engine = schema.getSpecifics().get("clickhouse.database.engine_full");
		if (engine == null || engine.isBlank()) engine = schema.getSpecifics().get("clickhouse.database.engine");
		if (engine != null && !engine.isBlank()) builder.space()._add("ENGINE = ")._add(engine);
		if (schema.getRemarks() != null) builder.space()._add("COMMENT ").sqlChar(schema.getRemarks());
	}
}
