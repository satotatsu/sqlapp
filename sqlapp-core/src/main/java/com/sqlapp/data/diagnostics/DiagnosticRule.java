/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import java.util.List;
import java.util.Objects;

/**
 * Description of a diagnostic rule. A rule ID is never changed or reused after
 * release; an incompatible change of meaning gets a new ID.
 *
 * @param id               stable rule ID
 * @param version          version of the rule's implementation
 * @param defaultSeverity  severity before policy overrides
 * @param title            short description
 * @param requiresLiveData whether failure depends on data that static analysis
 *                         cannot see
 * @param liveDataChecks   kinds of live data checks that could confirm or
 *                         refute a finding
 */
public record DiagnosticRule(String id, int version, DiagnosticSeverity defaultSeverity, String title,
		boolean requiresLiveData, List<String> liveDataChecks) {
	public DiagnosticRule {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(defaultSeverity, "defaultSeverity");
		Objects.requireNonNull(title, "title");
		liveDataChecks = List.copyOf(liveDataChecks);
	}
}
