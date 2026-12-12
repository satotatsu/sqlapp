/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

/** A file of DDL risk diagnostics cannot be read or written. */
public class DdlRiskFileException extends RuntimeException {
	private static final long serialVersionUID = 1L;

	public DdlRiskFileException(final String message, final Throwable cause) {
		super(message, cause);
	}
}
