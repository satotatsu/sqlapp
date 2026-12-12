/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

/**
 * Severity of a diagnostic finding, ordered from the least to the most severe.
 */
public enum DiagnosticSeverity {
	INFO, WARNING, ERROR;

	public boolean isAtLeast(final DiagnosticSeverity other) {
		return compareTo(other) >= 0;
	}
}
