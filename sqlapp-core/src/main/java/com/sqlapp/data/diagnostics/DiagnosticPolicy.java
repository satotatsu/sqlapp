/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Policy applied to diagnostic findings: severity overrides, suppressions and
 * the failure conditions. Applying a policy never rewrites inputs, changes or
 * rule outcomes; it only sets the effective severity and the matching
 * suppression.
 *
 * @param failOnSeverity        lowest effective severity of an unsuppressed
 *                              finding or configuration diagnostic that fails
 *                              the policy
 * @param failOnIndeterminate   whether an in-scope INDETERMINATE outcome fails
 *                              the policy
 * @param ruleSeverities        severity overrides by rule ID
 * @param suppressions          accepted risks
 * @param failOnLiveDataFailure whether an unsuppressed finding whose live-data
 *                              verification FAILED fails the policy, whatever
 *                              its severity
 */
public record DiagnosticPolicy(SeverityThreshold failOnSeverity, boolean failOnIndeterminate,
		Map<String, DiagnosticSeverity> ruleSeverities, List<DiagnosticSuppression> suppressions,
		boolean failOnLiveDataFailure) {

	/**
	 * Fails on ERROR, does not fail on INDETERMINATE, with no overrides or
	 * suppressions.
	 */
	public static final DiagnosticPolicy DEFAULT = new DiagnosticPolicy(SeverityThreshold.ERROR, false, Map.of(),
			List.of(), true);

	public DiagnosticPolicy {
		Objects.requireNonNull(failOnSeverity, "failOnSeverity");
		ruleSeverities = Map.copyOf(new LinkedHashMap<>(ruleSeverities));
		suppressions = List.copyOf(suppressions);
	}

	/** A policy that fails on live-data failures (the default). */
	public DiagnosticPolicy(final SeverityThreshold failOnSeverity, final boolean failOnIndeterminate,
			final Map<String, DiagnosticSeverity> ruleSeverities, final List<DiagnosticSuppression> suppressions) {
		this(failOnSeverity, failOnIndeterminate, ruleSeverities, suppressions, true);
	}

	/** @return this policy with another live-data failure condition */
	public DiagnosticPolicy withFailOnLiveDataFailure(final boolean value) {
		return new DiagnosticPolicy(failOnSeverity, failOnIndeterminate, ruleSeverities, suppressions, value);
	}

	/**
	 * Validates the policy against the known rules.
	 *
	 * @throws DiagnosticConfigurationException for an unknown rule ID, a duplicate
	 *                                          suppression or a missing reason
	 */
	public void validate(final Collection<DiagnosticRule> rules) {
		final Set<String> known = new HashSet<>();
		rules.forEach(rule -> known.add(rule.id()));
		for (final Map.Entry<String, DiagnosticSeverity> entry : ruleSeverities.entrySet()) {
			if (!known.contains(entry.getKey())) {
				throw new DiagnosticConfigurationException("Unknown rule ID in ruleSeverities: " + entry.getKey()
						+ ". Known rules: " + String.join(", ", known.stream().sorted().toList()));
			}
			Objects.requireNonNull(entry.getValue(), "severity of " + entry.getKey());
		}
		final Set<String> ids = new HashSet<>();
		final Set<List<Object>> keys = new HashSet<>();
		for (final DiagnosticSuppression suppression : suppressions) {
			if (suppression.id().isBlank()) {
				throw new DiagnosticConfigurationException("Suppression id must not be blank");
			}
			if (!ids.add(suppression.id())) {
				throw new DiagnosticConfigurationException("Duplicate suppression id: " + suppression.id());
			}
			if (!known.contains(suppression.ruleId())) {
				throw new DiagnosticConfigurationException(
						"Unknown rule ID in suppression '" + suppression.id() + "': " + suppression.ruleId());
			}
			if (suppression.reason() == null || suppression.reason().isBlank()) {
				throw new DiagnosticConfigurationException("Suppression '" + suppression.id()
						+ "' requires a reason. Record why the risk is accepted; a reason is never generated.");
			}
			if (!keys.add(List.of(suppression.ruleId(), suppression.target()))) {
				throw new DiagnosticConfigurationException("Duplicate suppression for rule " + suppression.ruleId()
						+ " and " + suppression.target().displayName() + ": " + suppression.id());
			}
		}
	}

	/**
	 * Sets the effective severity and the matching suppression of each finding, and
	 * reports suppressions that matched nothing.
	 */
	public Application apply(final List<DiagnosticFinding> findings) {
		final List<DiagnosticFinding> applied = new ArrayList<>(findings.size());
		final Set<String> used = new HashSet<>();
		for (final DiagnosticFinding finding : findings) {
			final DiagnosticSeverity severity = ruleSeverities.getOrDefault(finding.ruleId(),
					finding.defaultSeverity());
			DiagnosticSuppression matched = null;
			for (final DiagnosticSuppression suppression : suppressions) {
				if (suppression.matches(finding.ruleId(), finding.target())) {
					matched = suppression;
					used.add(suppression.id());
					break;
				}
			}
			applied.add(finding.withPolicy(severity, matched));
		}
		final List<ConfigurationDiagnostic> diagnostics = new ArrayList<>();
		for (final DiagnosticSuppression suppression : suppressions) {
			if (!used.contains(suppression.id())) {
				diagnostics.add(new ConfigurationDiagnostic(ConfigurationDiagnostic.UNUSED_SUPPRESSION,
						DiagnosticSeverity.WARNING,
						"Suppression '" + suppression.id() + "' for rule " + suppression.ruleId()
								+ " matched no finding: " + suppression.target().displayName()
								+ ". The target may have been renamed or the risk is gone.",
						suppression.id()));
			}
		}
		return new Application(applied, diagnostics);
	}

	/**
	 * Evaluates the failure conditions. Suppressed findings never fail the policy,
	 * not even when their live-data check failed; configuration diagnostics cannot
	 * be suppressed.
	 *
	 * @param findings                 findings after {@link #apply(List)}
	 * @param indeterminateEvaluations number of in-scope INDETERMINATE rule
	 *                                 outcomes
	 * @param configurationDiagnostics configuration diagnostics
	 */
	public PolicyEvaluation evaluate(final List<DiagnosticFinding> findings, final int indeterminateEvaluations,
			final List<ConfigurationDiagnostic> configurationDiagnostics) {
		final List<String> reasons = new ArrayList<>();
		final long failingFindings = findings.stream()
				.filter(finding -> !finding.isSuppressed() && failOnSeverity.fails(finding.effectiveSeverity()))
				.count();
		if (failingFindings > 0) {
			reasons.add(failingFindings + " unsuppressed finding(s) at or above " + failOnSeverity);
		}
		final long failingConfiguration = configurationDiagnostics.stream()
				.filter(diagnostic -> failOnSeverity.fails(diagnostic.severity())).count();
		if (failingConfiguration > 0) {
			reasons.add(failingConfiguration + " configuration diagnostic(s) at or above " + failOnSeverity);
		}
		if (failOnLiveDataFailure) {
			final long liveFailures = findings.stream().filter(
					finding -> !finding.isSuppressed() && finding.liveDataVerification() == VerificationStatus.FAILED)
					.count();
			if (liveFailures > 0) {
				reasons.add(liveFailures + " unsuppressed finding(s) failed the live-data check");
			}
		}
		if (failOnIndeterminate && indeterminateEvaluations > 0) {
			reasons.add(indeterminateEvaluations + " indeterminate rule evaluation(s) with failOnIndeterminate");
		}
		return new PolicyEvaluation(reasons.isEmpty(), reasons);
	}

	/**
	 * Findings with the policy applied and the resulting configuration diagnostics.
	 */
	public record Application(List<DiagnosticFinding> findings, List<ConfigurationDiagnostic> diagnostics) {
		public Application {
			findings = List.copyOf(findings);
			diagnostics = List.copyOf(diagnostics);
		}
	}

	/** Policy result. A failed policy is not an execution failure. */
	public record PolicyEvaluation(boolean passed, List<String> reasons) {
		public PolicyEvaluation {
			reasons = List.copyOf(reasons);
		}
	}
}
