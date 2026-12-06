/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads all requested columns in one system.columns query, in physical order.
 */
public class ClickHouseColumnReader extends ColumnReader {
	public ClickHouseColumnReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Column> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Column> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("columns.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Column column = new Column(getString(rs, COLUMN_NAME));
				column.setDialect(getDialect());
				column.setSchemaName(getString(rs, TABLE_SCHEMA));
				column.setTableName(getString(rs, TABLE_NAME));
				getDialect().setDbType(getString(rs, DATA_TYPE), null, null, column);
				String kind = getString(rs, "default_kind");
				String expression = getString(rs, "default_expression");
				if ("ALIAS".equals(kind) || "MATERIALIZED".equals(kind)) {
					column.setFormula(expression);
					column.getSpecifics().put("clickhouse.default_kind", kind);
				} else if ("DEFAULT".equals(kind))
					column.setDefaultValue(expression);
				else if (kind != null && !kind.isBlank())
					throw new SQLException("Unsupported ClickHouse default kind: " + kind);
				column.setRemarks(getString(rs, REMARKS));
				column.getSpecifics().put("clickhouse.compression_codec", getString(rs, "compression_codec"));
				for (String key : List.of("sorting_key", "partition_key"))
					if ("1".equals(getString(rs, key)))
						column.getSpecifics().put("clickhouse." + key, "true");
				result.add(column);
			}
		});
		return result;
	}
}
