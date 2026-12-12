/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import java.util.HashSet;

/** Shared validation for keys owned by one Schema table. */
final class PhysicalLayoutSupport {
	private PhysicalLayoutSupport() {
	}

	static String expression(String value) {
		if (value != null && value.isBlank())
			throw new IllegalArgumentException("Layout expression must not be blank");
		return value;
	}

	static void keys(ReferenceColumnCollection keys, String expression, Table table, boolean required) {
		if (expression != null && !keys.isEmpty())
			throw new IllegalArgumentException("Specify layout columns or an expression, not both");
		if (required && expression == null && keys.isEmpty())
			throw new IllegalArgumentException("Physical layout requires columns or an expression");
		if (!required && (expression != null || !keys.isEmpty()))
			throw new IllegalArgumentException("This physical layout mode does not accept keys");
		if (table == null)
			return;
		var found = new HashSet<Column>();
		for (ReferenceColumn key : keys) {
			Column column = table.getColumns().get(key.getName());
			if (column == null)
				throw new IllegalArgumentException(
						"Unknown physical layout column " + key.getName() + " in " + table.getName());
			if (!found.add(column))
				throw new IllegalArgumentException("Duplicate physical layout column " + key.getName());
			if (key.getTableName() != null && !key.getTableName().equals(table.getName()))
				throw new IllegalArgumentException("Physical layout column belongs to another table: " + key.getName());
			key.setColumn(column);
		}
	}

	static void add(ReferenceColumnCollection columns, String... names) {
		var found = new HashSet<String>();
		for (String name : names) {
			if (name == null || name.isBlank() || !found.add(name))
				throw new IllegalArgumentException("Physical layout column names must be nonblank and unique");
			columns.add(name);
		}
	}
}
