/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;

/**
 * What the drift match check covered and what it did not.
 *
 * @param checkedObjectTypes   object types evaluated by the rules
 * @param uncheckedCategories  categories that were not checked at all
 * @param expressionComparison how expression text was compared
 * @param inputNotes           caller statements and fixed notes about the
 *                             inputs
 */
public record SchemaDriftCoverage(List<String> checkedObjectTypes, List<String> uncheckedCategories,
		String expressionComparison, List<String> inputNotes) {

	public static final List<String> CHECKED_OBJECT_TYPES = List.of("SCHEMA", "TABLE", "COLUMN", "PRIMARY_KEY",
			"UNIQUE_CONSTRAINT", "FOREIGN_KEY", "CHECK_CONSTRAINT", "INDEX", "VIEW", "MVIEW", "SEQUENCE");

	public static final List<String> UNCHECKED_CATEGORIES = List.of("ROUTINES", "TRIGGERS", "SYNONYMS", "TYPES",
			"PRIVILEGES", "USERS_AND_ROLES", "PARTITIONS", "VIEW_COLUMNS", "EXPRESSION_NORMALIZATION", "DATA");

	/** Value of {@link #expressionComparison()} in this release. */
	public static final String TEXT_WITHOUT_NORMALIZATION = "TEXT_WITHOUT_NORMALIZATION";

	public static final String SCOPE_NOTE = "Only the containers of the expected input were compared; objects "
			+ "outside them were not read or checked.";

	/**
	 * Recorded when a property left unset in the expected Schema matches any actual
	 * value.
	 */
	public static final String UNSET_EXPECTED_NOTE = "Properties that the expected Schema leaves unset were "
			+ "treated as database defaults and not compared.";

	public SchemaDriftCoverage {
		checkedObjectTypes = List.copyOf(checkedObjectTypes);
		uncheckedCategories = List.copyOf(uncheckedCategories);
		inputNotes = List.copyOf(inputNotes);
	}
}
