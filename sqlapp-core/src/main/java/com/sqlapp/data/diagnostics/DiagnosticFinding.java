/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A detected risk. The default and effective severities are both retained, and
 * a suppression is recorded beside the finding rather than removing it.
 *
 * @param id                   finding ID, unique within a result
 * @param ruleId               stable rule ID
 * @param changeId             ID of the diagnosed change, or {@code null} when
 *                             not change based
 * @param target               structured target
 * @param defaultSeverity      the rule's severity
 * @param effectiveSeverity    severity after policy overrides
 * @param evidence             how the finding was reached
 * @param reason               why the risk was detected
 * @param action               recommended action
 * @param reference            optional reference URL
 * @param requiresLiveData     whether live data decides the actual failure
 * @param liveDataChecks       checks that could verify the finding
 * @param liveDataVerification state of the live data verification
 * @param suppression          matching suppression, or {@code null}
 * @param provenance           extra facts about the source, for example an
 *                             adapted severity
 */
public record DiagnosticFinding(String id, String ruleId, String changeId, DiagnosticTarget target,
		DiagnosticSeverity defaultSeverity, DiagnosticSeverity effectiveSeverity, EvidenceMethod evidence,
		String reason, String action, String reference, boolean requiresLiveData, List<String> liveDataChecks,
		VerificationStatus liveDataVerification, DiagnosticSuppression suppression, Map<String, String> provenance) {
	public DiagnosticFinding {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(defaultSeverity, "defaultSeverity");
		Objects.requireNonNull(effectiveSeverity, "effectiveSeverity");
		Objects.requireNonNull(evidence, "evidence");
		Objects.requireNonNull(reason, "reason");
		Objects.requireNonNull(action, "action");
		Objects.requireNonNull(liveDataVerification, "liveDataVerification");
		liveDataChecks = List.copyOf(liveDataChecks);
		provenance = Map.copyOf(provenance);
	}

	public boolean isSuppressed() {
		return suppression != null;
	}

	public DiagnosticFinding withPolicy(final DiagnosticSeverity severity, final DiagnosticSuppression matched) {
		return new DiagnosticFinding(id, ruleId, changeId, target, defaultSeverity, severity, evidence, reason, action,
				reference, requiresLiveData, liveDataChecks, liveDataVerification, matched, provenance);
	}

	/**
	 * @return this finding with the combined status of its live-data checks; the
	 *         static outcome, evidence and severity are unchanged
	 */
	public DiagnosticFinding withLiveDataVerification(final VerificationStatus status) {
		return new DiagnosticFinding(id, ruleId, changeId, target, defaultSeverity, effectiveSeverity, evidence, reason,
				action, reference, requiresLiveData, liveDataChecks, status, suppression, provenance);
	}
}
