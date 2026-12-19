/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.sqlapp.data.diagnostics.DiagnosticRule;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;

/**
 * The generic DDL risk rules of the first release. Rule IDs are never changed
 * or reused; a change of meaning gets a new ID. Locking, table rewrites, online
 * DDL and implicit commits are product-specific and not diagnosed by these
 * rules.
 */
public final class DdlRiskRules {
	/** Ruleset ID recorded in results and reports. */
	public static final String RULESET_ID = "sqlapp-ddl";
	/** Version of the ruleset as a whole. */
	public static final int RULESET_VERSION = 4;

	public static final DiagnosticRule DROP_TABLE = new DiagnosticRule("DDL001", 1, DiagnosticSeverity.ERROR,
			"Existing table is dropped", true, List.of("ROW_COUNT"));
	public static final DiagnosticRule DROP_COLUMN = new DiagnosticRule("DDL002", 1, DiagnosticSeverity.ERROR,
			"Existing column is dropped", true, List.of("NON_NULL_COUNT"));
	public static final DiagnosticRule NARROWING_TYPE_CHANGE = new DiagnosticRule("DDL003", 1,
			DiagnosticSeverity.WARNING, "Column type narrows its value range or changes its type family", true,
			List.of("VALUE_RANGE", "SCALE_LOSS", "MAX_LENGTH", "CONVERTIBILITY"));
	public static final DiagnosticRule SET_NOT_NULL = new DiagnosticRule("DDL004", 1, DiagnosticSeverity.WARNING,
			"Existing column becomes NOT NULL", true, List.of("NULL_COUNT"));
	public static final DiagnosticRule ADD_UNIQUENESS = new DiagnosticRule("DDL005", 1, DiagnosticSeverity.WARNING,
			"Unique constraint, primary key or unique index is added to an existing table", true,
			List.of("DUPLICATE_COUNT", "NULL_COUNT"));
	public static final DiagnosticRule ADD_NOT_NULL_COLUMN = new DiagnosticRule("DDL006", 1, DiagnosticSeverity.WARNING,
			"NOT NULL column is added to an existing table", true, List.of("ROW_COUNT"));

	public static final DiagnosticRule ADD_FOREIGN_KEY = new DiagnosticRule("DDL007", 1, DiagnosticSeverity.WARNING,
			"Foreign key is added to an existing table", true, List.of("ORPHAN_COUNT"));
	public static final DiagnosticRule ADD_CHECK = new DiagnosticRule("DDL008", 1, DiagnosticSeverity.WARNING,
			"CHECK constraint is added to an existing table", true, List.of("CHECK_VIOLATION_COUNT"));
	public static final DiagnosticRule ATTACH_PARTITION = new DiagnosticRule("DDL009", 1,
			DiagnosticSeverity.WARNING, "Existing table becomes a partition", false, List.of());
	public static final DiagnosticRule DETACH_PARTITION = new DiagnosticRule("DDL010", 1,
			DiagnosticSeverity.WARNING, "Partition becomes a table of its own", false, List.of());
	public static final DiagnosticRule SHARE_PARTITION_FUNCTION = new DiagnosticRule("DDL011", 1,
			DiagnosticSeverity.WARNING, "Table shares a partition function with another table", false, List.of());
	/** All rules in ID order. */
	public static final List<DiagnosticRule> ALL = List.of(DROP_TABLE, DROP_COLUMN, NARROWING_TYPE_CHANGE, SET_NOT_NULL,
			ADD_UNIQUENESS, ADD_NOT_NULL_COLUMN, ADD_FOREIGN_KEY, ADD_CHECK, ATTACH_PARTITION, DETACH_PARTITION,
			SHARE_PARTITION_FUNCTION);

	private static final Map<String, DiagnosticRule> BY_ID = ALL.stream()
			.collect(Collectors.toUnmodifiableMap(DiagnosticRule::id, Function.identity()));

	private DdlRiskRules() {
	}

	/** @return the rule, or {@code null} when the ID is unknown */
	public static DiagnosticRule get(final String id) {
		return BY_ID.get(id);
	}
}
