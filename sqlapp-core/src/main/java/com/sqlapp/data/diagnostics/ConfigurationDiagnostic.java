/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import java.util.Objects;

/**
 * A problem with the configuration that does not stop the run, such as a
 * suppression that matched no finding. It cannot be suppressed.
 */
public record ConfigurationDiagnostic(String code, DiagnosticSeverity severity, String message,
		String suppressionId) {
	public static final String UNUSED_SUPPRESSION = "CONFIG_UNUSED_SUPPRESSION";

	public ConfigurationDiagnostic {
		Objects.requireNonNull(code, "code");
		Objects.requireNonNull(severity, "severity");
		Objects.requireNonNull(message, "message");
	}
}
