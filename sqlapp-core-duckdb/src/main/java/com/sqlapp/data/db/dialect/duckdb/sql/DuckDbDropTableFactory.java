/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package com.sqlapp.data.db.dialect.duckdb.sql;

import com.sqlapp.data.db.dialect.duckdb.util.DuckDbSqlBuilder;
import com.sqlapp.data.db.sql.AbstractDropTableFactory;
import com.sqlapp.data.schemas.Table;

/**
 * {@code DROP TABLE} for DuckDB, which has no {@code CASCADE CONSTRAINTS}
 * clause. Dependent objects are not dropped with the table.
 */
public class DuckDbDropTableFactory extends AbstractDropTableFactory<DuckDbSqlBuilder> {

	@Override
	protected void addDropObject(final Table obj, final DuckDbSqlBuilder builder) {
		builder.drop().table().ifExists(getOptions().isDropIfExists());
		builder.name(obj, getOptions().isDecorateSchemaName());
		addTableComment(obj, builder);
	}
}
