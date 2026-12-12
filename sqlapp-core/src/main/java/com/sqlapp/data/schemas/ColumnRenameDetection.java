/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

/**
 * Whether the schema diff treats a removed and an added column as one renamed
 * column.
 */
public enum ColumnRenameDetection {
	/**
	 * Never infer a rename: a column whose name disappears is dropped and a new
	 * name is added. This is the default, because a wrong guess would silently keep
	 * the old values in a column with a different meaning, and most databases
	 * cannot add a column in the middle of a table anyway.
	 */
	NONE,
	/**
	 * When exactly one column is removed and one is added at the same position,
	 * treat them as a rename. More than one change in the same gap is rejected as
	 * ambiguous.
	 */
	INFER,
	/**
	 * Treat only the declared pairs of {@link ColumnRenameDeclarations} as renames,
	 * wherever the columns are. Every other column with a new name is a DROP and an
	 * ADD, as with {@link #NONE}.
	 */
	EXPLICIT
}
