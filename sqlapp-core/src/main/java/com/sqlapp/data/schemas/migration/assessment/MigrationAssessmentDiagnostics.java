/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.migration.assessment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.DiagnosticTarget;
import com.sqlapp.data.diagnostics.EvidenceMethod;
import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.migration.assessment.MigrationAssessment.Finding;

/**
 * Presents migration assessment findings in the shared diagnostic form. The
 * conversion is for display only: {@link MigrationAssessment#hasBlockers()} and
 * every other assessment decision stay unchanged, and the original severity and
 * evidence are kept as provenance. The assessment has no notion of "no risk
 * detected" or "indeterminate", so none is invented here.
 */
public final class MigrationAssessmentDiagnostics {
	/** Provenance key of the original assessment severity. */
	public static final String ORIGINAL_SEVERITY = "assessmentSeverity";
	/** Provenance key of the original assessment evidence. */
	public static final String ORIGINAL_EVIDENCE = "assessmentEvidence";

	private MigrationAssessmentDiagnostics() {
	}

	/** BLOCKER becomes ERROR, WARNING stays WARNING and REVIEW becomes INFO. */
	public static DiagnosticSeverity severity(final MigrationAssessment.Severity severity) {
		return switch (severity) {
		case BLOCKER -> DiagnosticSeverity.ERROR;
		case WARNING -> DiagnosticSeverity.WARNING;
		case REVIEW -> DiagnosticSeverity.INFO;
		};
	}

	/** @return one diagnostic finding per assessment finding, in the same order */
	public static List<DiagnosticFinding> toFindings(final MigrationAssessment assessment) {
		final List<DiagnosticFinding> result = new ArrayList<>(assessment.findings().size());
		int sequence = 0;
		for (final Finding finding : assessment.findings()) {
			final DiagnosticSeverity severity = severity(finding.severity());
			final Map<String, String> provenance = new LinkedHashMap<>();
			provenance.put(ORIGINAL_SEVERITY, finding.severity().name());
			provenance.put(ORIGINAL_EVIDENCE, finding.evidence().name());
			result.add(new DiagnosticFinding(String.format(Locale.ROOT, "A%04d", ++sequence), finding.ruleId(), null,
					target(finding.object()), severity, severity, evidence(finding.evidence()), finding.reason(),
					finding.action(), finding.reference(), false, List.of(), VerificationStatus.NOT_PERFORMED, null,
					provenance));
		}
		return result;
	}

	private static EvidenceMethod evidence(final MigrationAssessment.Evidence evidence) {
		// DATABASE evidence is read from catalog metadata, not measured from rows, so
		// no assessment finding counts as LIVE_DATA. The original is in the provenance.
		return EvidenceMethod.STATIC_SCHEMA;
	}

	private static DiagnosticTarget target(final MigrationAssessment.ObjectId object) {
		if (object == null) {
			return new DiagnosticTarget(null, null, "DATABASE", null, null);
		}
		return new DiagnosticTarget(object.catalog(), object.schema(), object.type() == null ? "OBJECT" : object.type(),
				object.table(), object.name());
	}
}
