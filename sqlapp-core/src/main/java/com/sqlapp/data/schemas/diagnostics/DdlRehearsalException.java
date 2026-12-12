/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

/**
 * The rehearsal could not be carried out: the connection, reading the schema
 * back or another step outside the rehearsed statements failed.
 */
public class DdlRehearsalException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public DdlRehearsalException(final String message) {
		super(message);
	}

	public DdlRehearsalException(final String message, final Throwable cause) {
		super(message, cause);
	}
}
