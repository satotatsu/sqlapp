/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

/** Why the schema diff treated a column pair as a rename. */
public enum RenameSource {
	/**
	 * Declared in the column rename declarations (columnRenameDetection EXPLICIT).
	 */
	DECLARED,
	/** Inferred from the column positions (columnRenameDetection INFER). */
	INFERRED
}
