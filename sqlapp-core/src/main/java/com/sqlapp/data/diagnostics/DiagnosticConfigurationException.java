/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

/**
 * Invalid diagnostic configuration. It is an execution failure, never an
 * indeterminate outcome.
 */
public class DiagnosticConfigurationException extends IllegalArgumentException {
	private static final long serialVersionUID = 1L;

	public DiagnosticConfigurationException(final String message) {
		super(message);
	}
}
