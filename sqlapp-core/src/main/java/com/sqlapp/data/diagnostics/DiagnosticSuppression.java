/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import java.util.Objects;

/**
 * Deliberate acceptance of a detected risk. It matches by rule ID and exact
 * target, requires a reason and never changes the original outcome.
 */
public record DiagnosticSuppression(String id, String ruleId, DiagnosticTarget target, String reason) {
	public DiagnosticSuppression {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(target, "target");
	}

	public boolean matches(final String findingRuleId, final DiagnosticTarget findingTarget) {
		return ruleId.equals(findingRuleId) && target.equals(findingTarget);
	}
}
