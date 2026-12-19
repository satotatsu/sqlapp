/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package com.sqlapp.data.db.dialect.duckdb.sql;

import java.util.List;

import com.sqlapp.data.db.sql.AbstractMergeFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.dialect.duckdb.util.DuckDbSqlBuilder;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * MERGE INTO for DuckDB 1.4+. Older DuckDB releases have no MERGE statement.
 */
public class DuckDbMergeFactory extends AbstractMergeFactory<DuckDbSqlBuilder> {

	@Override
	public List<SqlOperation> createSql(final Table table) {
		if (!getDialect().supportsMerge()) {
			throw new UnsupportedOperationException("DuckDB MERGE requires DuckDB 1.4 or later: " + table.getName());
		}
		return super.createSql(table);
	}

	/**
	 * Generated columns are neither updated nor inserted, but the USING row must
	 * still provide a value for every source column.
	 */
	@Override
	protected String getValueDefinitionForMerge(final Column column) {
		if (!CommonUtils.isEmpty(column.getFormula())) {
			return "NULL";
		}
		return super.getValueDefinitionForMerge(column);
	}
}
