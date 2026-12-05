/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Table;

final class DatabricksDmlSupport {
	private DatabricksDmlSupport() {
	}

	static void validate(Table table, Dialect dialect) {
		if (table.getColumns().isEmpty())
			throw new IllegalArgumentException("Databricks INSERT requires columns");
		for (var column : table.getColumns()) {
			if (column.getArrayDimension() > 0)
				throw new UnsupportedOperationException(
						"No automatic Databricks INSERT mapping for " + column.getName());
			if (column.getDataType() == DataType.OTHER) {
				com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(column.getDataTypeName(), dialect);
			}
			if (dialect.getDbDataType(column) == null)
				throw new IllegalArgumentException("No Databricks type mapping for " + column.getDataType());
		}
	}
}
