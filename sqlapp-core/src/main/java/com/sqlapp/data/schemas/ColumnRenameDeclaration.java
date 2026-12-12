/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

/**
 * One declared column rename: the column {@code from} of the table is renamed
 * to {@code to}. Every name is compared exactly, letter case included. A
 * {@code null} catalog or schema name means "not set" and matches only a table
 * whose catalog or schema name is not set either; it is not a wildcard.
 *
 * @param catalogName catalog of the table, or {@code null}
 * @param schemaName  schema of the table, or {@code null}
 * @param tableName   table name
 * @param from        column name before the change
 * @param to          column name after the change
 * @param note        why the column is renamed, or {@code null}
 */
public record ColumnRenameDeclaration(String catalogName, String schemaName, String tableName, String from, String to,
		String note) {

	public ColumnRenameDeclaration {
		tableName = required(tableName, "tableName");
		from = required(from, "from");
		to = required(to, "to");
		if (from.equals(to)) {
			throw new ColumnRenameDeclarationException(
					"A column rename needs two different names: " + describe(catalogName, schemaName, tableName, from));
		}
	}

	/**
	 * @return the same rename in the other direction, used for the reverse diff of
	 *         version-down SQL
	 */
	public ColumnRenameDeclaration reversed() {
		return new ColumnRenameDeclaration(catalogName, schemaName, tableName, to, from, note);
	}

	/**
	 * @param table a table
	 * @return true when the table has exactly this catalog, schema and table name
	 */
	public boolean isFor(final Table table) {
		return table != null && java.util.Objects.equals(catalogName, table.getCatalogName())
				&& java.util.Objects.equals(schemaName, table.getSchemaName()) && tableName.equals(table.getName());
	}

	/**
	 * @return the table, for messages
	 */
	public String tableDisplayName() {
		final StringBuilder builder = new StringBuilder();
		if (catalogName != null) {
			builder.append(catalogName).append('.');
		}
		if (schemaName != null) {
			builder.append(schemaName).append('.');
		}
		return builder.append(tableName).toString();
	}

	@Override
	public String toString() {
		return tableDisplayName() + ": " + from + " -> " + to;
	}

	private static String describe(final String catalogName, final String schemaName, final String tableName,
			final String column) {
		return (catalogName == null ? "" : catalogName + ".") + (schemaName == null ? "" : schemaName + ".") + tableName
				+ "." + column;
	}

	private static String required(final String value, final String name) {
		if (value == null || value.isEmpty()) {
			throw new ColumnRenameDeclarationException(name + " is required in a column rename declaration");
		}
		return value;
	}
}
