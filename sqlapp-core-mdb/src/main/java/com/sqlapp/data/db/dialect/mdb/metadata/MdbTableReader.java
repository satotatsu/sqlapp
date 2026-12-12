/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package com.sqlapp.data.db.dialect.mdb.metadata;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.jdbc.metadata.JdbcTableReader;
import com.sqlapp.data.db.dialect.mdb.MdbFileLoader;
import com.sqlapp.data.db.dialect.mdb.MdbUnresolvedTables;
import com.sqlapp.data.db.dialect.mdb.rowiterator.MdbRowIteratorHandler;
import com.sqlapp.data.db.dialect.mdb.util.MdbColumnSupport;
import com.sqlapp.data.db.dialect.mdb.util.MdbRelationshipSupport;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import com.sqlapp.data.db.metadata.IndexReader;
import com.sqlapp.data.db.metadata.TableObjectReader;
import com.sqlapp.data.db.metadata.UniqueConstraintReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Table;

import io.github.spannm.jackcess.Database;

/** Reads Access table details in bulk, with a generic JDBC fallback. */
public class MdbTableReader extends JdbcTableReader {

	public MdbTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new MdbColumnReader(this.getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new MdbIndexReader(this.getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return new MdbPrimaryKeyConstraintReader(this.getDialect());
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return new MdbForeignKeyConstraintReader(this.getDialect());
	}

	/**
	 * Adds the Access tables that UCanAccess did not load into its SQL mirror. They
	 * are marked with {@link MdbFileLoader#UNRESOLVED_TABLE} instead of being
	 * silently omitted. Local tables read their rows directly from the file.
	 */
	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Table> tables = new ArrayList<>(super.doGetAll(connection, context, productVersionInfo));
		try {
			final Database database = MdbMetadataSupport.database(connection);
			if (database == null) {
				return tables;
			}
			final String requested = coalesce(getObjectName(context), getObjectName());
			final Table reference = tables.isEmpty() ? null : tables.get(0);
			for (final String name : MdbUnresolvedTables.find(connection, database)) {
				if (MdbMetadataSupport.matchesName(requested, name)) {
					tables.add(unresolvedTable(database, name, reference));
				}
			}
			return tables;
		} catch (final SQLException | IOException e) {
			throw new RuntimeException("Failed to read Access tables", e);
		}
	}

	private static String coalesce(final String first, final String second) {
		return first == null || first.isEmpty() ? second : first;
	}

	private Table unresolvedTable(final Database database, final String name, final Table reference)
			throws IOException {
		final Table table = new Table(name);
		if (reference != null) {
			table.setCatalogName(reference.getCatalogName());
			table.setSchemaName(reference.getSchemaName());
		}
		table.getSpecifics().put(MdbFileLoader.UNRESOLVED_TABLE, Boolean.TRUE);
		final var metadata = database.getTableMetaData(name);
		if (metadata != null && metadata.isLinked()) {
			table.getSpecifics().put(MdbFileLoader.LINKED_DATABASE, metadata.getLinkedDbName());
			table.getSpecifics().put(MdbFileLoader.LINKED_TABLE, metadata.getLinkedTableName());
		} else if (database.getFile() != null) {
			table.setRowIteratorHandler(new MdbRowIteratorHandler(database.getFile().toPath(), name));
		}
		return table;
	}

	@Override
	protected void setMetadataDetail(final Connection connection, final ParametersContext context,
			final List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return;
		}
		try {
			final var database = MdbMetadataSupport.database(connection);
			if (database != null) {
				MdbMetadataSupport.withDatabase(connection, database, () -> loadAccessDetails(connection, tables));
				return;
			}
		} catch (final IOException e) {
			throw new RuntimeException("Failed to read Access table details", e);
		}
		for (final Table table : tables) {
			table.setDialect(this.getDialect());
			loadTableObjects(connection, getColumnReader(), table);
			loadTableObjects(connection, getUniqueConstraintReader(), table);
			loadTableObjects(connection, getIndexReader(), table);
			loadTableObjects(connection, getForeignKeyConstraintReader(), table);
		}
	}

	private void loadAccessDetails(final Connection connection, final List<Table> tables) {
		final Map<String, Table> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		for (final Table table : tables) {
			table.setDialect(getDialect());
			byName.put(table.getName(), table);
		}
		// Each reader runs once. Attach all columns before binding constraints.
		for (final var column : getColumnReader().getAllFull(connection)) {
			final Table table = byName.get(column.getTableName());
			if (table != null) {
				table.getColumns().add(column);
			}
		}
		// The JDBC catalog has no columns for tables missing from the SQL mirror.
		for (final Table table : tables) {
			if (Boolean.TRUE.equals(table.getSpecifics().get(MdbFileLoader.UNRESOLVED_TABLE, Boolean.class))
					&& table.getColumns().isEmpty()) {
				addPhysicalColumns(connection, table);
			}
		}
		for (final var key : getUniqueConstraintReader().getAllFull(connection)) {
			final Table table = byName.get(key.getTableName());
			if (table != null) {
				table.getConstraints().add(key);
			}
		}
		for (final var index : getIndexReader().getAllFull(connection)) {
			final Table table = byName.get(index.getTableName());
			if (table != null) {
				table.getIndexes().add(index);
			}
		}
		for (final var key : getForeignKeyConstraintReader().getAllFull(connection)) {
			final Table table = byName.get(key.getTableName());
			if (table != null) {
				MdbRelationshipSupport.bindColumns(key, table, byName.get(key.getRelatedTableName()));
				table.getConstraints().add(key);
			}
		}
	}

	private void addPhysicalColumns(final Connection connection, final Table table) {
		try {
			final var source = MdbMetadataSupport.table(MdbMetadataSupport.database(connection), table.getName());
			if (source == null) {
				return;
			}
			for (final var column : source.getColumns()) {
				table.getColumns().add(MdbColumnSupport.read(column));
			}
		} catch (final SQLException | IOException e) {
			throw new RuntimeException("Failed to read Access columns of " + table.getName(), e);
		}
	}

	private void loadTableObjects(final Connection connection, final TableObjectReader<?> reader, final Table table) {
		reader.setCatalogName(table.getCatalogName());
		reader.setSchemaName(table.getSchemaName());
		reader.setObjectName(table.getName());
		setTableObjects(connection, reader, table);
	}
}
