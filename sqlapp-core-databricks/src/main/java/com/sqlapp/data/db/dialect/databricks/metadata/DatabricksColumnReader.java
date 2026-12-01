/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.metadata;

import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Columns are supplemental: identity, generated expressions and defaults need
 * SHOW CREATE.
 */
public class DatabricksColumnReader extends ColumnReader {
	public DatabricksColumnReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Column> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		DatabricksMetadataSupport.normalize(context);
		List<Column> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("columns.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Column column = new Column(getString(rs, COLUMN_NAME));
				column.setDialect(getDialect());
				column.setCatalogName(getString(rs, TABLE_CATALOG));
				column.setSchemaName(getString(rs, TABLE_SCHEMA));
				column.setTableName(getString(rs, TABLE_NAME));
				String nullable = getString(rs, "is_nullable");
				if (!"YES".equals(nullable) && !"NO".equals(nullable))
					throw new SQLException("Invalid Databricks nullability for " + column.getName());
				column.setNullable("YES".equals(nullable));
				String nativeType = getString(rs, "full_data_type");
				if (nativeType == null || nativeType.isBlank())
					throw new SQLException("Missing Databricks column type for " + column.getName());
				if (!getDialect().setDbType(nativeType, null, null, column)) {
					column.setDataType(DataType.OTHER);
					column.setDataTypeName(nativeType);
				}
				if (column.getDataType() == DataType.OTHER)
					column.setConverter(new com.sqlapp.data.converter.DefaultConverter())
							.setFormatter(new com.sqlapp.data.converter.DefaultConverter());
				if (com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.json(nativeType))
					column.setTypeStructure(
							com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.structure(nativeType));
				column.setRemarks(getString(rs, REMARKS));
				result.add(column);
			}
		});
		return result;
	}
}
