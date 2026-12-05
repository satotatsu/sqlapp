/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.duckdb.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.duckdb.DuckDb;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.AtomicTableReplacementProvider;

/**
 * DuckDB staged replacement. DuckDB has no table locks: its optimistic MVCC
 * aborts a transaction that conflicts with a concurrent change to the same
 * rows, but rows another connection inserts while the replacement runs stay
 * next to the replaced rows. The database must therefore be written by this job
 * only, which a file opened read-write by one process ensures for other
 * processes. DuckDB has no triggers or row-level security.
 * <p>
 * DuckDB checks a foreign key against the rows committed before the
 * transaction: deleting a referenced row fails even after the referencing rows
 * were deleted in the same transaction. Tables referenced by a foreign key are
 * therefore refused.
 * </p>
 */
public final class DuckDbAtomicTableReplacementProvider implements AtomicTableReplacementProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof DuckDb;
	}

	@Override
	public void validate(final Connection connection) throws SQLException {
		if (!connection.getMetaData().supportsTransactions()) {
			throw new SQLException("DuckDB staged replacement requires transactions.");
		}
	}

	private static final Pattern REFERENCES = Pattern
			.compile("REFERENCES\\s+(?:\"?([^\"\\s.(]+)\"?\\.)?\"?([^\"\\s.(]+)\"?\\s*\\(", Pattern.CASE_INSENSITIVE);

	@Override
	public void validateTables(final Connection connection, final List<Table> tables) throws SQLException {
		// No triggers, rules or row-level security to escape the replacement.
		if (tables.isEmpty()) {
			return;
		}
		final Set<String> selected = new HashSet<>();
		for (final Table table : tables) {
			selected.add(key(table.getSchemaName(), table.getName()));
		}
		// constraint_text, since duckdb_constraints() has no referenced_table before
		// 1.1.
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT schema_name, table_name, constraint_text"
						+ " FROM duckdb_constraints() WHERE constraint_type = 'FOREIGN KEY'")) {
			while (rows.next()) {
				final Matcher matcher = REFERENCES.matcher(String.valueOf(rows.getString(3)));
				if (!matcher.find()) {
					throw new IllegalArgumentException("DuckDB staged replacement cannot read the foreign key of "
							+ rows.getString(1) + "." + rows.getString(2) + ".");
				}
				final String schema = matcher.group(1) == null ? rows.getString(1) : matcher.group(1);
				if (selected.contains(key(schema, matcher.group(2)))) {
					throw new IllegalArgumentException("DuckDB staged replacement cannot replace " + schema + "."
							+ matcher.group(2) + ": the foreign key of " + rows.getString(1) + "." + rows.getString(2)
							+ " references it, and DuckDB does not delete referenced rows in the transaction that"
							+ " deleted the referencing rows. Recreate the tables without foreign keys, for example"
							+ " with createForeignKeys: false.");
				}
			}
		}
	}

	private static String key(final String schema, final String table) {
		return (schema == null ? "main" : schema).toLowerCase(Locale.ROOT) + "." + table.toLowerCase(Locale.ROOT);
	}

	@Override
	public boolean deletesReferencedRows() {
		return false;
	}

	@Override
	public List<String> lockSql(final Dialect dialect, final List<Table> tables) {
		return List.of();
	}
}
