/*
	* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
	*
	* This file is part of sqlapp-core-databricks.
	*/
package com.sqlapp.data.db.dialect.databricks.metadata;

import static com.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.db.metadata.ExcludeConstraintReader;
import com.sqlapp.data.db.metadata.IndexReader;
import com.sqlapp.data.db.metadata.MviewReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;

/** Databricks Unity Catalog metadata reader (Runtime 10.4 LTS+). */
public class DatabricksMviewReader extends MviewReader {

	protected DatabricksMviewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		DatabricksMetadataSupport.normalize(context);
		final SqlNode node = getSqlNodeCache().getString("mviews.sql");
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Table view = createTable(getString(rs, TABLE_NAME));

				view.setSchemaName(getString(rs, TABLE_SCHEMA));
				view.setRemarks(getString(rs, REMARKS));
				view.setCatalogName(getString(rs, TABLE_CATALOG));
				result.add(view);
			}
		});
		for (Table view : result)
			view.setDefinition(DatabricksDdl.read(connection, getDialect(), view));
		return result;
	}

	static String stripTerminator(final String sql) {
		String text = sql.strip();
		while (text.endsWith(";")) {
			text = text.substring(0, text.length() - 1).strip();
		}
		return text;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new DatabricksColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return null;
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
