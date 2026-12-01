/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.IndexReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Set-based skipping-index metadata. These indexes never enforce uniqueness.
 */
public class ClickHouseIndexReader extends IndexReader {

	public ClickHouseIndexReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Index> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Index> indexes = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("indexes.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Index index = new Index(getString(rs, "index_name"));
				index.setSchemaName(getString(rs, "table_schema"));
				index.setTableName(getString(rs, "table_name"));
				index.setUnique(false);
				index.setStatement(getString(rs, "expr"));
				index.getSpecifics().put("clickhouse.type", getString(rs, "type_full"));
				index.getSpecifics().put("clickhouse.granularity", getString(rs, "granularity"));
				indexes.add(index);
			}
		});
		return indexes;
	}
}
