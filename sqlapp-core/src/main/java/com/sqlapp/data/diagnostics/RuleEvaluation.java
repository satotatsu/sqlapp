/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import java.util.List;
import java.util.Objects;

/**
 * Evaluation of one rule against one in-scope change. RISK_DETECTED links at
 * least one finding; a finding can be shared, for example by a unique index
 * that backs a unique constraint already diagnosed.
 */
public record RuleEvaluation(String ruleId, int ruleVersion, String changeId, RuleOutcome outcome,
		EvidenceMethod evidence, List<String> findingIds, String note) {
	public RuleEvaluation {
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(changeId, "changeId");
		Objects.requireNonNull(outcome, "outcome");
		Objects.requireNonNull(evidence, "evidence");
		findingIds = List.copyOf(findingIds);
		if (outcome == RuleOutcome.RISK_DETECTED && findingIds.isEmpty()) {
			throw new IllegalArgumentException("RISK_DETECTED requires a finding: " + ruleId + " " + changeId);
		}
		if (outcome != RuleOutcome.RISK_DETECTED && !findingIds.isEmpty()) {
			throw new IllegalArgumentException("Only RISK_DETECTED has findings: " + ruleId + " " + changeId);
		}
	}
}
