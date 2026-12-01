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
import com.sqlapp.data.db.metadata.CheckConstraintReader;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.db.metadata.ExcludeConstraintReader;
import com.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import com.sqlapp.data.db.metadata.IndexReader;
import com.sqlapp.data.db.metadata.TableReader;
import com.sqlapp.data.db.metadata.UniqueConstraintReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;

/** Databricks Unity Catalog metadata reader (Runtime 10.4 LTS+). */
public class DatabricksTableReader extends TableReader {

	protected DatabricksTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		DatabricksMetadataSupport.normalize(context);
		final SqlNode node = getSqlNodeCache().getString("tables.sql");
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Table table = createTable(getString(rs, TABLE_NAME));

				table.setSchemaName(getString(rs, TABLE_SCHEMA));
				table.setRemarks(getString(rs, REMARKS));
				table.setCatalogName(getString(rs, TABLE_CATALOG));
				String type = getString(rs, "table_type");
				if ("MATERIALIZED_VIEW".equals(type) || "STREAMING_TABLE".equals(type)
						&& !((com.sqlapp.data.db.dialect.databricks.Databricks) getDialect())
								.supportsMaterializedViewMetadata())
					throw new SQLException("Specialized Databricks relation requires dedicated metadata support: "
							+ type + " " + table.getName());
				table.getSpecifics().put("databricks.table_type", type);
				if ("MANAGED".equals(type) || "EXTERNAL".equals(type))
					table.setStorageManagement(type);
				String format = getString(rs, "data_source_format");
				if (format != null) {
					if ("DELTA".equalsIgnoreCase(format) || "ICEBERG".equalsIgnoreCase(format))
						table.setTableFormat(format);
					else
						table.setFileFormat(format);
				}
				table.getSpecifics().put("databricks.data_source_format", getString(rs, "data_source_format"));
				result.add(table);
			}
		});
		// SHOW CREATE has no set-based equivalent. Run only after closing the listing
		// result set.
		for (Table table : result)
			table.setDefinition(DatabricksDdl.read(connection, getDialect(), table));
		return result;
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Table> tables)
			throws SQLException {
		super.setMetadataDetail(connection, context, tables);
		for (Table table : tables)
			com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.enrich(table);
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
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return ((com.sqlapp.data.db.dialect.databricks.Databricks) getDialect()).supportsConstraintMetadata()
				? new DatabricksUniqueConstraintReader(getDialect())
				: null;
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return null;
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return ((com.sqlapp.data.db.dialect.databricks.Databricks) getDialect()).supportsConstraintMetadata()
				? new DatabricksForeignKeyConstraintReader(getDialect())
				: null;
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
