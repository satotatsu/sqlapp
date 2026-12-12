/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.migration.assessment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.schemas.migration.assessment.MigrationAssessment.Evidence;
import com.sqlapp.data.schemas.migration.assessment.MigrationAssessment.Finding;
import com.sqlapp.data.schemas.migration.assessment.MigrationAssessment.ObjectId;
import com.sqlapp.data.schemas.migration.assessment.MigrationAssessment.Severity;

class MigrationAssessmentDiagnosticsTest {
	@Test
	void severitiesAreMappedAndTheAssessmentIsUnchanged() {
		final MigrationAssessment assessment = new MigrationAssessment(List.of(
				new Finding("R1", Severity.BLOCKER, Evidence.DATABASE, new ObjectId("c", "s", "TABLE", "t"), "r",
						"a", null),
				new Finding("R2", Severity.WARNING, Evidence.SCHEMA, null, "r", "a", "https://example.invalid"),
				new Finding("R3", Severity.REVIEW, Evidence.MANUAL_CHECK, null, "r", "a", null)), List.of());
		final List<DiagnosticFinding> findings = MigrationAssessmentDiagnostics.toFindings(assessment);
		assertEquals(List.of(DiagnosticSeverity.ERROR, DiagnosticSeverity.WARNING, DiagnosticSeverity.INFO),
				findings.stream().map(DiagnosticFinding::effectiveSeverity).toList());
		assertEquals("BLOCKER",
				findings.getFirst().provenance().get(MigrationAssessmentDiagnostics.ORIGINAL_SEVERITY));
		assertEquals("DATABASE",
				findings.getFirst().provenance().get(MigrationAssessmentDiagnostics.ORIGINAL_EVIDENCE));
		assertEquals("t", findings.getFirst().target().name());
		assertTrue(assessment.hasBlockers());
		assertEquals(3, assessment.findings().size());
	}
}
