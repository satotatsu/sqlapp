/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

/**
 * A live-data check could not run: the connection failed, a table or column
 * does not exist in the connected database, or a query failed for another
 * reason than a timeout. This is an execution failure, never an indeterminate
 * result.
 */
public class DdlRiskLiveDataException extends RuntimeException {
	private static final long serialVersionUID = 1L;

	public DdlRiskLiveDataException(final String message, final Throwable cause) {
		super(message, cause);
	}
}
