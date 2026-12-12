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

/**
 * Counts of a drift match check. Every number can be recomputed from the
 * details; the numbers of items, evaluations and findings need not match.
 */
public record SchemaDriftSummary(int items, int inScopeItems, int outOfScopeItems,
		Map<SchemaDriftItemKind, Integer> inScopeItemsByKind, Map<OutOfScopeReason, Integer> outOfScopeByReason,
		int ruleEvaluations, Map<RuleOutcome, Integer> outcomes, int findings,
		Map<DiagnosticSeverity, Integer> unsuppressedFindingsBySeverity, int suppressedFindings,
		int unusedSuppressions, int configurationDiagnostics) {

	public SchemaDriftSummary {
		inScopeItemsByKind = Map.copyOf(inScopeItemsByKind);
		outOfScopeByReason = Map.copyOf(outOfScopeByReason);
		outcomes = Map.copyOf(outcomes);
		unsuppressedFindingsBySeverity = Map.copyOf(unsuppressedFindingsBySeverity);
	}

	public static SchemaDriftSummary of(final List<SchemaDriftItem> items, final List<RuleEvaluation> evaluations,
			final List<DiagnosticFinding> findings, final List<ConfigurationDiagnostic> configurationDiagnostics) {
		final Map<SchemaDriftItemKind, Integer> kinds = zero(SchemaDriftItemKind.class);
		final Map<OutOfScopeReason, Integer> reasons = zero(OutOfScopeReason.class);
		int inScope = 0;
		for (final SchemaDriftItem item : items) {
			if (item.scope() == DiagnosticScope.IN_SCOPE) {
				inScope++;
				kinds.merge(item.kind(), 1, Integer::sum);
			} else {
				reasons.merge(item.outOfScopeReason(), 1, Integer::sum);
			}
		}
		final Map<RuleOutcome, Integer> outcomes = zero(RuleOutcome.class);
		evaluations.forEach(evaluation -> outcomes.merge(evaluation.outcome(), 1, Integer::sum));
		final Map<DiagnosticSeverity, Integer> severities = zero(DiagnosticSeverity.class);
		int suppressed = 0;
		for (final DiagnosticFinding finding : findings) {
			if (finding.isSuppressed()) {
				suppressed++;
			} else {
				severities.merge(finding.effectiveSeverity(), 1, Integer::sum);
			}
		}
		final int unused = (int) configurationDiagnostics.stream()
				.filter(diagnostic -> ConfigurationDiagnostic.UNUSED_SUPPRESSION.equals(diagnostic.code())).count();
		return new SchemaDriftSummary(items.size(), inScope, items.size() - inScope, kinds, reasons,
				evaluations.size(), outcomes, findings.size(), severities, suppressed, unused,
				configurationDiagnostics.size());
	}

	private static <E extends Enum<E>> Map<E, Integer> zero(final Class<E> type) {
		final Map<E, Integer> map = new EnumMap<>(type);
		for (final E value : type.getEnumConstants()) {
			map.put(value, 0);
		}
		return map;
	}
}
