/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticScope;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.RuleEvaluation;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.diagnostics.VerificationStatus;

/**
 * Counts computed only from the details of a result, so they can be recomputed
 * from a stored report. Changes, rule evaluations and findings are different
 * units and need not add up.
 */
public record DdlRiskSummary(int changes, int inScopeChanges, int outOfScopeChanges,
		Map<OutOfScopeReason, Integer> outOfScopeByReason, int ruleEvaluations, Map<RuleOutcome, Integer> outcomes,
		int findings, Map<DiagnosticSeverity, Integer> unsuppressedFindingsBySeverity, int suppressedFindings,
		int unusedSuppressions, int configurationDiagnostics, int sqlFilesNotAnalyzed,
		Map<VerificationStatus, Integer> findingsByLiveDataVerification) {

	public DdlRiskSummary {
		outOfScopeByReason = Map.copyOf(outOfScopeByReason);
		outcomes = Map.copyOf(outcomes);
		unsuppressedFindingsBySeverity = Map.copyOf(unsuppressedFindingsBySeverity);
		findingsByLiveDataVerification = Map.copyOf(findingsByLiveDataVerification);
	}

	public static DdlRiskSummary of(final List<SchemaChange> changes, final List<RuleEvaluation> evaluations,
			final List<DiagnosticFinding> findings, final List<ConfigurationDiagnostic> configurationDiagnostics,
			final DdlRiskCoverage coverage) {
		final Map<OutOfScopeReason, Integer> reasons = new EnumMap<>(OutOfScopeReason.class);
		for (final OutOfScopeReason reason : OutOfScopeReason.values()) {
			reasons.put(reason, 0);
		}
		int inScope = 0;
		for (final SchemaChange change : changes) {
			if (change.scope() == DiagnosticScope.IN_SCOPE) {
				inScope++;
			} else {
				reasons.merge(change.outOfScopeReason(), 1, Integer::sum);
			}
		}
		final Map<RuleOutcome, Integer> outcomes = new EnumMap<>(RuleOutcome.class);
		for (final RuleOutcome outcome : RuleOutcome.values()) {
			outcomes.put(outcome, 0);
		}
		evaluations.forEach(evaluation -> outcomes.merge(evaluation.outcome(), 1, Integer::sum));
		final Map<DiagnosticSeverity, Integer> severities = new EnumMap<>(DiagnosticSeverity.class);
		for (final DiagnosticSeverity severity : DiagnosticSeverity.values()) {
			severities.put(severity, 0);
		}
		int suppressed = 0;
		for (final DiagnosticFinding finding : findings) {
			if (finding.isSuppressed()) {
				suppressed++;
			} else {
				severities.merge(finding.effectiveSeverity(), 1, Integer::sum);
			}
		}
		final Map<VerificationStatus, Integer> live = new EnumMap<>(VerificationStatus.class);
		for (final VerificationStatus status : VerificationStatus.values()) {
			live.put(status, 0);
		}
		findings.forEach(finding -> live.merge(finding.liveDataVerification(), 1, Integer::sum));
		final int unused = (int) configurationDiagnostics.stream()
				.filter(diagnostic -> ConfigurationDiagnostic.UNUSED_SUPPRESSION.equals(diagnostic.code())).count();
		return new DdlRiskSummary(changes.size(), inScope, changes.size() - inScope, reasons, evaluations.size(),
				outcomes, findings.size(), severities, suppressed, unused, configurationDiagnostics.size(),
				coverage.sqlFilesNotAnalyzed().size(), live);
	}
}
