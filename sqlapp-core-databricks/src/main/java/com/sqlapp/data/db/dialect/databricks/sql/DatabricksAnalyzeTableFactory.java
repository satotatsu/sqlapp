/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import com.sqlapp.data.schemas.Table;

/** Collects optimizer statistics for the requested table only. */
public class DatabricksAnalyzeTableFactory extends AbstractAnalyzeTableFactory<DatabricksSqlBuilder> {
	@Override
	protected void addAnalyzeTable(Table table, DatabricksSqlBuilder builder) {
		if (table.getName() == null || table.getName().isBlank())
			throw new IllegalArgumentException("Databricks ANALYZE requires a table name");
		builder._add("ANALYZE TABLE ").name(table, getOptions().isDecorateSchemaName())._add(" COMPUTE STATISTICS");
	}
}
