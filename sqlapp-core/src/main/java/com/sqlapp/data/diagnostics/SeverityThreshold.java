/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

/**
 * The lowest effective severity that fails a policy. {@link #NONE} disables the
 * severity condition only; the indeterminate condition is evaluated separately.
 */
public enum SeverityThreshold {
	INFO, WARNING, ERROR, NONE;

	public boolean fails(final DiagnosticSeverity severity) {
		return this != NONE && severity.isAtLeast(DiagnosticSeverity.valueOf(name()));
	}
}
