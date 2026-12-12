/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.sqlapp.data.diagnostics.DiagnosticRule;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;

/**
 * The rules of the schema drift match check. Rule IDs are never changed or
 * reused; an incompatible change of meaning gets a new ID.
 */
public final class SchemaDriftRules {

	public static final String RULESET_ID = "sqlapp-drift";

	public static final int RULESET_VERSION = 1;

	public static final DiagnosticRule MISSING_OBJECT = rule("DRIFT001", DiagnosticSeverity.ERROR,
			"Expected object is missing in the actual database");

	public static final DiagnosticRule EXTRA_OBJECT = rule("DRIFT002", DiagnosticSeverity.WARNING,
			"Actual database has an object that is not expected");

	public static final DiagnosticRule COLUMN_DEFINITION = rule("DRIFT003", DiagnosticSeverity.ERROR,
			"Column definition differs");

	public static final DiagnosticRule COLUMN_DEFAULT = rule("DRIFT004", DiagnosticSeverity.WARNING,
			"Column default differs");

	public static final DiagnosticRule CONSTRAINT_DEFINITION = rule("DRIFT005", DiagnosticSeverity.ERROR,
			"Constraint definition differs");

	public static final DiagnosticRule INDEX_DEFINITION = rule("DRIFT006", DiagnosticSeverity.WARNING,
			"Index definition differs");

	public static final DiagnosticRule VIEW_DEFINITION = rule("DRIFT007", DiagnosticSeverity.WARNING,
			"View or materialized view definition differs");

	public static final DiagnosticRule SEQUENCE_DEFINITION = rule("DRIFT008", DiagnosticSeverity.WARNING,
			"Sequence attributes differ");

	public static final DiagnosticRule NAME_DIFFERS = rule("DRIFT009", DiagnosticSeverity.INFO,
			"Same constraint or index under a different name");

	public static final DiagnosticRule OTHER_PROPERTY = rule("DRIFT010", DiagnosticSeverity.INFO,
			"Other property of a checked object differs");

	public static final List<DiagnosticRule> ALL = List.of(MISSING_OBJECT, EXTRA_OBJECT, COLUMN_DEFINITION,
			COLUMN_DEFAULT, CONSTRAINT_DEFINITION, INDEX_DEFINITION, VIEW_DEFINITION, SEQUENCE_DEFINITION,
			NAME_DIFFERS, OTHER_PROPERTY);

	private static final Map<String, DiagnosticRule> BY_ID = ALL.stream()
			.collect(Collectors.toUnmodifiableMap(DiagnosticRule::id, Function.identity()));

	private SchemaDriftRules() {
	}

	private static DiagnosticRule rule(final String id, final DiagnosticSeverity severity, final String title) {
		return new DiagnosticRule(id, 1, severity, title, false, List.of());
	}

	/** Returns the rule with the ID, or {@code null}. */
	public static DiagnosticRule get(final String id) {
		return BY_ID.get(id);
	}
}
