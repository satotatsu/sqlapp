/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-clickhouse.
 */
package com.sqlapp.data.db.dialect.clickhouse.metadata;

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

/** ClickHouse 24.8+ metadata reader. Complete object DDL is authoritative. */
public class ClickHouseTableReader extends TableReader {

	protected ClickHouseTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final SqlNode node = getSqlNodeCache().getString("tables.sql");
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Table table = createTable(getString(rs, TABLE_NAME));

				table.setSchemaName(getString(rs, TABLE_SCHEMA));
				table.setRemarks(getString(rs, REMARKS));
				final String ddl = getString(rs, "create_table_query");
				if (ddl == null || ddl.isBlank()) {
					throw new SQLException("ClickHouse CREATE definition unavailable: " + table.getName());
				}
				table.setDefinition(ClickHouseViewReader.stripTerminator(ddl));
				for (final String field : List.of("engine", "engine_full", "partition_key", "sorting_key",
						"primary_key", "sampling_key")) {
					table.getSpecifics().put("clickhouse." + field, getString(rs, field));
				}
				result.add(table);
			}
		});
		return result;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new ClickHouseColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new ClickHouseIndexReader(getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return null;
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return null;
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return null;
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
