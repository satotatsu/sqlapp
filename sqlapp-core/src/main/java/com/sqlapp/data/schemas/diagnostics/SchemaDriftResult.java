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
 * Immutable result of {@link SchemaDriftAnalyzer}. A failed policy is reported
 * by {@link #policyPassed()}, never by an exception. {@code RISK_DETECTED}
 * outcomes mean that drift was detected.
 */
public record SchemaDriftResult(String rulesetId, int rulesetVersion, List<DiagnosticRule> rules,
		DriftDatabaseCondition database, List<SchemaDriftItem> items, List<RuleEvaluation> evaluations,
		List<DiagnosticFinding> findings, List<ConfigurationDiagnostic> configurationDiagnostics,
		SchemaDriftCoverage coverage, SchemaDriftSummary summary, DiagnosticPolicy policy,
		PolicyEvaluation policyResult) {

	public SchemaDriftResult {
		Objects.requireNonNull(rulesetId, "rulesetId");
		rules = List.copyOf(rules);
		Objects.requireNonNull(database, "database");
		items = List.copyOf(items);
		evaluations = List.copyOf(evaluations);
		findings = List.copyOf(findings);
		configurationDiagnostics = List.copyOf(configurationDiagnostics);
		Objects.requireNonNull(coverage, "coverage");
		Objects.requireNonNull(summary, "summary");
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(policyResult, "policyResult");
	}

	public boolean policyPassed() {
		return policyResult.passed();
	}
}
