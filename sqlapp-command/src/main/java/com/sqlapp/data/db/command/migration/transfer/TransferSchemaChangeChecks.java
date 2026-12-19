/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

/**
 * Stable Schema warning categories and authorization checks for data-impacting
 * DDL.
 */
public final class TransferSchemaChangeChecks {
	public static final String DATA_IMPACT = "[SCHEMA_DATA_IMPACT]";
	public static final String UNRESOLVED = "[SCHEMA_DIFF_UNRESOLVED]";
	/**
	 * Target CREATE names adjusted to avoid collisions; definitions are retained.
	 */
	public static final String NAME_ADJUSTMENT = "[SCHEMA_NAME_ADJUSTED]";
	/** Name mapping retains opaque source SQL expressions verbatim. */
	public static final String MAPPING_EXPRESSIONS = "[SCHEMA_MAPPING_EXPRESSIONS]";
	/**
	 * A column DEFAULT was translated for the target, possibly with reported
	 * differences.
	 */
	public static final String DEFAULT_CONVERTED = "[SCHEMA_DEFAULT_CONVERTED]";
	/**
	 * A column DEFAULT could not be translated and is omitted from the target until
	 * corrected or accepted.
	 */
	public static final String DEFAULT_UNRESOLVED = "[SCHEMA_DEFAULT_UNRESOLVED]";
	/**
	 * A sequence that column DEFAULTs reference already exists in the target and is
	 * used without comparing its definition.
	 */
	public static final String SEQUENCE_EXISTING = "[SCHEMA_SEQUENCE_EXISTING]";
	/**
	 * Index types of the source product that the target does not use were dropped.
	 */
	public static final String INDEX_TYPE = "[SCHEMA_INDEX_TYPE]";
	/**
	 * A CHECK condition was translated for the target, with a reported difference
	 * in behavior.
	 */
	public static final String CHECK_CONVERTED = "[SCHEMA_CHECK_CONVERTED]";
	/**
	 * A CHECK condition could not be translated and is not created on the target
	 * until it is created by hand or accepted as absent.
	 */
	public static final String CHECK_UNRESOLVED = "[SCHEMA_CHECK_UNRESOLVED]";
	/**
	 * The predicate of a filtered index could not be translated, so the index is
	 * not created on the target.
	 */
	public static final String INDEX_PREDICATE_UNRESOLVED = "[SCHEMA_INDEX_PREDICATE_UNRESOLVED]";
	/**
	 * The target has no filtered indexes; a non-unique index is created without its
	 * predicate and covers every row.
	 */
	public static final String INDEX_PREDICATE_DROPPED = "[SCHEMA_INDEX_PREDICATE_DROPPED]";
	/** The expression of a computed column was translated for the target. */
	public static final String COMPUTED_CONVERTED = "[SCHEMA_COMPUTED_CONVERTED]";
	/**
	 * The expression of a computed column could not be translated; the column is a
	 * regular column holding the copied values.
	 */
	public static final String COMPUTED_UNRESOLVED = "[SCHEMA_COMPUTED_UNRESOLVED]";
	/**
	 * A decimal column without a declared precision is created with an explicit
	 * precision and scale, because the target would otherwise round its values.
	 */
	public static final String NUMERIC_PRECISION = "[SCHEMA_NUMERIC_PRECISION]";
	/**
	 * Source collations and character sets are not carried to another product: the
	 * target database default decides comparisons, sorting and unique checks.
	 */
	public static final String COLLATION = "[SCHEMA_COLLATION]";
	/**
	 * A character column whose length counts characters is created with a national
	 * character type, such as SQL Server {@code NVARCHAR}, or keeps its type on a
	 * target whose lengths count bytes.
	 */
	public static final String CHARACTER_LENGTH = "[SCHEMA_CHARACTER_LENGTH]";

	private TransferSchemaChangeChecks() {
	}

	/**
	 * Review may contain the SQL even when execution of these changes is disabled.
	 */
	public static boolean executionBlocked(TransferJobConfiguration configuration,
			TransferSchemaPreparation.Plan plan) {
		return !plan.applicable() || !configuration.allowDestructiveSchemaChanges()
				&& plan.warnings().stream().anyMatch(warning -> warning.startsWith(DATA_IMPACT));
	}

	public static long unresolvedCount(TransferSchemaPreparation.Plan plan) {
		return plan.warnings().stream().filter(warning -> warning.startsWith(UNRESOLVED)).count();
	}

	/** Number of column defaults that remain open before cutover. */
	public static long openDefaultCount(TransferSchemaPreparation.Plan plan) {
		return plan.defaults().stream().filter(TransferDefaultConversion::isOpen).count();
	}
}
