/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.util.Objects;

/**
 * Reads only the rows whose column is greater than or equal to a lower bound,
 * such as the rows that an incremental load copies again. The bound is text in
 * the form the column's type converter reads, such as an ISO date-time or a
 * plain decimal, so a source and a target with different column types apply the
 * same bound, each converted to its own type.
 *
 * @param columnName the column; NOT NULL, so that no row escapes the filter
 * @param lowerBound inclusive lower bound
 */
public record BulkMigrationRowFilter(String columnName, String lowerBound) {
	public BulkMigrationRowFilter {
		if (columnName == null || columnName.isBlank())
			throw new IllegalArgumentException("A row filter needs a column.");
		Objects.requireNonNull(lowerBound, "lowerBound");
	}

	/** The same bound on another column, such as the mapped target column. */
	public BulkMigrationRowFilter onColumn(final String name) {
		return new BulkMigrationRowFilter(name, lowerBound);
	}
}
