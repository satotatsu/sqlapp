/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;
import com.sqlapp.util.AbstractSqlBuilder;

/** Set-based Delta MERGE, using the shared source-table and action options. */
public class DatabricksMergeTableFactory extends AbstractMergeTableFactory<AbstractSqlBuilder<?>> {
	@Override
	public List<SqlOperation> createSql(Table table) {
		DatabricksDmlSupport.validate(table, getDialect());
		if (table.getColumns().stream().anyMatch(Column::isIdentity))
			throw new UnsupportedOperationException("Automatic MERGE into identity tables is not supported");
		String source = getTableOptions().getTempTableName().apply(table);
		if (source == null || source.isBlank() || source.equalsIgnoreCase(table.getName()))
			throw new IllegalArgumentException("MERGE_TABLE requires a distinct source-table name");
		return super.createSql(table);
	}

	@Override
	protected void addOn(Table table, SqlSignature signature, String target, String source,
			AbstractSqlBuilder<?> builder) {
		if (signature.getSelectedColumnsHolder().getKeyColumns().isEmpty())
			throw new IllegalArgumentException("Databricks MERGE requires matching key columns");
		super.addOn(table, signature, target, source, builder);
	}
}
