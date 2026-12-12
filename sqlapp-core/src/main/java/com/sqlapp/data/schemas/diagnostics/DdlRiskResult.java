/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.DiagnosticPolicy.PolicyEvaluation;
import com.sqlapp.data.diagnostics.DiagnosticRule;
import com.sqlapp.data.diagnostics.RuleEvaluation;

/**
 * Immutable result of {@link DdlRiskAnalyzer}. A failed policy is reported here
 * with {@link #policyPassed()} {@code false}; it is not an exception. The
 * result is not a safety guarantee: see {@link #coverage()} and the
 * out-of-scope and indeterminate counts.
 */
public record DdlRiskResult(String rulesetId, int rulesetVersion, List<DiagnosticRule> rules,
		DatabaseCondition database, List<SchemaChange> changes, List<RuleEvaluation> evaluations,
		List<DiagnosticFinding> findings, List<ConfigurationDiagnostic> configurationDiagnostics,
		DdlRiskCoverage coverage, DdlRiskSummary summary, DiagnosticPolicy policy, PolicyEvaluation policyResult,
		DdlRiskLiveData liveData) {

	public DdlRiskResult {
		Objects.requireNonNull(rulesetId, "rulesetId");
		rules = List.copyOf(rules);
		Objects.requireNonNull(database, "database");
		changes = List.copyOf(changes);
		evaluations = List.copyOf(evaluations);
		findings = List.copyOf(findings);
		configurationDiagnostics = List.copyOf(configurationDiagnostics);
		Objects.requireNonNull(coverage, "coverage");
		Objects.requireNonNull(summary, "summary");
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(policyResult, "policyResult");
		Objects.requireNonNull(liveData, "liveData");
	}

	public boolean policyPassed() {
		return policyResult.passed();
	}
}
