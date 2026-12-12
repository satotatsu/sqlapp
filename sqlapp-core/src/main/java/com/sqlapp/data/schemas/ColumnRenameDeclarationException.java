/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

/**
 * Column rename declarations that cannot be used: a required name is missing,
 * two declarations conflict, or a declaration contradicts the schemas being
 * compared.
 */
public class ColumnRenameDeclarationException extends IllegalArgumentException {

	private static final long serialVersionUID = 1L;

	public ColumnRenameDeclarationException(final String message) {
		super(message);
	}
}
