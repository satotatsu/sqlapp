/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.transfer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.defaultvalue.CheckConditionMigration;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Converts CHECK constraints and filtered-index predicates of the planned
 * target tables to the target product. A condition without a translation is
 * left out of the target DDL and reported, like an unresolved DEFAULT; an index
 * whose predicate has no translation is not created.
 */
final class TransferCheckConversions {

	private TransferCheckConversions() {
	}

	/**
	 * Converts the CHECK constraints in place.
	 *
	 * @param sourceDialect product that read the source, or {@code null} when
	 *                      unknown (nothing is converted)
	 * @param targetDialect target product
	 * @param targets       planned target tables by source table name
	 * @param policy        compatibility policy for the findings
	 * @param settings      DEFAULT conversion settings; their function mappings
	 *                      also apply here
	 * @param warnings      receives the findings
	 */
	static void apply(final Dialect sourceDialect, final Dialect targetDialect, final Map<String, Table> targets,
			final TransferJobConfiguration.CompatibilityPolicy policy,
			final TransferJobConfiguration.DefaultConversion settings, final List<String> warnings) {
		if (sourceDialect == null || sourceDialect.getProductName() == null
				|| sourceDialect.getProductName().equals(targetDialect.getProductName())) {
			return;
		}
		final var mappings = settings == null
				? List.<com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping>of()
				: settings.mappings();
		for (final Table table : targets.values()) {
			final List<Column> columns = new ArrayList<>(table.getColumns());
			for (final var constraint : List.copyOf(table.getConstraints())) {
				if (!(constraint instanceof CheckConstraint check)) {
					continue;
				}
				final var result = CheckConditionMigration.convert(check.getExpression(), columns, sourceDialect,
						targetDialect, mappings);
				if (report(table, check.getName(), result, policy, warnings)) {
					check.setExpression(result.targetExpression());
				} else {
					table.getConstraints().remove(check);
				}
			}
			for (final var index : List.copyOf(table.getIndexes())) {
				if (index.getWhere() == null || index.getWhere().isBlank()) {
					continue;
				}
				final String label = "Table " + table.getName() + ": index " + index.getName() + " WHERE "
						+ index.getWhere();
				if (!targetDialect.supportsPartialIndexes()) {
					if (index.isUnique()) {
						table.getIndexes().remove(index);
						TransferSchemaPreparation.compatibility(policy, warnings,
								TransferSchemaChangeChecks.INDEX_PREDICATE_UNRESOLVED + " " + label
										+ " is not created: " + targetDialect.getProductName()
										+ " has no filtered indexes, and without the predicate the index would reject rows the source accepts. Enforce the uniqueness another way before cutover.");
					} else {
						index.setWhere(null);
						TransferSchemaPreparation.compatibility(policy, warnings,
								TransferSchemaChangeChecks.INDEX_PREDICATE_DROPPED + " " + label + ": "
										+ targetDialect.getProductName()
										+ " has no filtered indexes, so the index covers every row.");
					}
					continue;
				}
				final var result = CheckConditionMigration.convertIndexPredicate(index.getWhere(), columns,
						sourceDialect, targetDialect, mappings);
				if (!result.converted()) {
					// Without its predicate a filtered index would cover other rows, and a
					// unique one would reject rows the source accepts.
					table.getIndexes().remove(index);
					TransferSchemaPreparation.compatibility(policy, warnings,
							TransferSchemaChangeChecks.INDEX_PREDICATE_UNRESOLVED + " " + label
									+ " is not created on the target: no translation for " + result.unsupported()
									+ ". Create an equivalent index before cutover"
									+ (index.isUnique() ? "; until then the target does not enforce its uniqueness."
											: "."));
					continue;
				}
				index.setWhere(result.targetExpression());
				for (final String difference : result.differences()) {
					TransferSchemaPreparation.compatibility(policy, warnings, TransferSchemaChangeChecks.CHECK_CONVERTED
							+ " " + label + " becomes " + result.targetExpression() + ": " + difference + ".");
				}
			}
			for (final Column column : columns) {
				if (column.getFormula() == null || column.getFormula().isBlank()) {
					continue;
				}
				final var result = CheckConditionMigration.convertValue(column.getFormula(), columns, sourceDialect,
						targetDialect, mappings);
				final String label = "Table " + table.getName() + ", column " + column.getName() + " AS ("
						+ result.sourceExpression() + ")";
				if (!result.converted()) {
					// A regular column keeps the copied values; they are no longer computed.
					column.setFormula(null);
					column.setFormulaPersisted(false);
					TransferSchemaPreparation.compatibility(policy, warnings,
							TransferSchemaChangeChecks.COMPUTED_UNRESOLVED + " " + label
									+ " is created as a regular column: no translation for " + result.unsupported()
									+ ". Copied values are kept but not recomputed; define the expression on the target before cutover.");
					continue;
				}
				column.setFormula(result.targetExpression());
				for (final String difference : result.differences()) {
					TransferSchemaPreparation.compatibility(policy, warnings,
							TransferSchemaChangeChecks.COMPUTED_CONVERTED + " " + label + " becomes ("
									+ result.targetExpression() + "): " + difference + ".");
				}
				if (!result.mappings().isEmpty()) {
					warnings.add(TransferSchemaChangeChecks.COMPUTED_CONVERTED + " " + label + " becomes ("
							+ result.targetExpression() + ") by " + String.join(", ", result.mappings())
							+ "; the mapped functions are not verified.");
				}
				if (!column.isFormulaPersisted() && !targetDialect.supportsVirtualGeneratedColumns()) {
					column.setFormulaPersisted(true);
					warnings.add(TransferSchemaChangeChecks.COMPUTED_CONVERTED + " " + label + " is STORED: "
							+ targetDialect.getProductName()
							+ " computes generated columns only when rows are written, so the value takes space but reads the same.");
				}
			}
			for (final Column column : columns) {
				final CheckConstraint check = column.getCheckConstraint();
				if (check == null || check.getExpression() == null) {
					continue;
				}
				final var result = CheckConditionMigration.convert(check.getExpression(), columns, sourceDialect,
						targetDialect, mappings);
				if (report(table, check.getName() == null ? column.getName() : check.getName(), result, policy,
						warnings)) {
					check.setExpression(result.targetExpression());
				} else {
					column.setCheck(null);
				}
			}
		}
	}

	/** @return whether the condition is kept */
	private static boolean report(final Table table, final String name, final CheckConditionMigration.Result result,
			final TransferJobConfiguration.CompatibilityPolicy policy, final List<String> warnings) {
		final String label = "Table " + table.getName() + ": CHECK " + (name == null ? "" : name + " ") + "("
				+ result.sourceExpression() + ")";
		if (!result.converted()) {
			TransferSchemaPreparation.compatibility(policy, warnings,
					TransferSchemaChangeChecks.CHECK_UNRESOLVED + " " + label
							+ " is not created on the target: no translation for " + result.unsupported()
							+ ". Create an equivalent constraint before cutover, or accept its absence.");
			return false;
		}
		for (final String difference : result.differences()) {
			TransferSchemaPreparation.compatibility(policy, warnings, TransferSchemaChangeChecks.CHECK_CONVERTED + " "
					+ label + " becomes (" + result.targetExpression() + "): " + difference + ".");
		}
		if (!result.mappings().isEmpty()) {
			warnings.add(TransferSchemaChangeChecks.CHECK_CONVERTED + " " + label + " becomes ("
					+ result.targetExpression() + ") by " + String.join(", ", result.mappings())
					+ "; the mapped functions are not verified.");
		}
		return true;
	}

	/**
	 * Keeps the existing target's text of a CHECK constraint or filtered-index
	 * predicate that says the same as the planned one, so APPLY_DIFFERENCES does
	 * not drop and add it again.
	 *
	 * @param existing table read from the target
	 * @param desired  planned table, changed in place
	 * @param dialect  target dialect
	 */
	static void keepEquivalentChecks(final Table existing, final Table desired, final Dialect dialect) {
		final List<Column> columns = new ArrayList<>(desired.getColumns());
		for (final var constraint : desired.getConstraints()) {
			if (constraint instanceof CheckConstraint check
					&& existing.getConstraints().get(check.getName()) instanceof CheckConstraint current
					&& CheckConditionMigration.equivalent(check.getExpression(), current.getExpression(), columns,
							dialect)) {
				check.setExpression(current.getExpression());
			}
		}
		for (final var index : desired.getIndexes()) {
			final var before = existing.getIndexes().get(index.getName());
			if (index.getWhere() != null && before != null && before.getWhere() != null
					&& CheckConditionMigration.equivalent(index.getWhere(), before.getWhere(), columns, dialect)) {
				index.setWhere(before.getWhere());
			}
		}
		for (final Column column : desired.getColumns()) {
			final Column before = existing.getColumns().get(column.getName());
			if (column.getCheckConstraint() != null && before != null && before.getCheckConstraint() != null
					&& CheckConditionMigration.equivalent(column.getCheck(), before.getCheck(), columns, dialect)) {
				column.setCheck(before.getCheck());
			}
		}
	}

	/**
	 * Gives decimal columns without a declared precision (PostgreSQL
	 * {@code numeric}, Oracle {@code NUMBER}) the widest precision the target
	 * allows. Targets that require a precision would otherwise create them with a
	 * default one, such as MySQL {@code DECIMAL(10,0)} or SQL Server
	 * {@code DECIMAL(18,0)}, and round every fraction away.
	 */
	static void unboundedDecimals(final Dialect targetDialect, final Map<String, Table> targets,
			final TransferJobConfiguration.CompatibilityPolicy policy, final List<String> warnings) {
		for (final Table table : targets.values()) {
			for (final Column column : table.getColumns()) {
				if (column.getLength() != null
						|| column.getDataType() != com.sqlapp.data.db.datatype.DataType.DECIMAL
								&& column.getDataType() != com.sqlapp.data.db.datatype.DataType.NUMERIC
						|| column.getFormula() != null && !targetDialect.declaresComputedColumnType()) {
					continue;
				}
				final String natural = targetDialect.createSqlBuilder()
						.typeDefinition(column.getDataType(), null, null, null).toString();
				if (!natural.contains("(")) {
					continue; // The target has an unconstrained decimal too.
				}
				final var type = targetDialect.getDbDataTypes().getDbType(column.getDataType());
				final Integer precision = type instanceof com.sqlapp.data.db.datatype.PrecisionProperties<?> p
						? p.getMaxPrecision()
						: null;
				final String label = "Table " + table.getName() + ", column " + column.getName() + " "
						+ column.getDataType() + " without precision";
				if (precision == null) {
					TransferSchemaPreparation.compatibility(policy, warnings,
							TransferSchemaChangeChecks.NUMERIC_PRECISION + " " + label + " is created as "
									+ natural.trim() + " on " + targetDialect.getProductName()
									+ ": fractions and larger values may not fit. Declare a precision before copying.");
					continue;
				}
				final Integer maxScale = type instanceof com.sqlapp.data.db.datatype.ScaleProperties<?> s
						? s.getMaxScale()
						: null;
				final int scale = Math.min(maxScale == null ? precision / 2 : maxScale, precision / 2);
				column.setLength(precision);
				column.setScale(scale);
				TransferSchemaPreparation.compatibility(policy, warnings, TransferSchemaChangeChecks.NUMERIC_PRECISION
						+ " " + label + " is created as " + column.getDataType() + "(" + precision + "," + scale
						+ ") on " + targetDialect.getProductName() + " instead of " + natural.trim() + ": values keep "
						+ scale + " decimal places and up to " + (precision - scale)
						+ " integer digits. Check the largest source values and change the precision if needed.");
			}
		}
	}

	/**
	 * Removes source collations and character sets between products: their names
	 * belong to the source product (SQL Server {@code Japanese_CI_AS}, MySQL
	 * {@code utf8mb4_0900_ai_ci}, PostgreSQL {@code "C"}) and the target rejects
	 * them or has no such clause. The target database default then decides
	 * comparisons, sorting and unique checks, which is reported; columns whose
	 * collation differs from the one most source columns use are named, since their
	 * case or accent rules are the ones most likely lost.
	 */
	static void collations(final Dialect sourceDialect, final Dialect targetDialect, final Map<String, Table> targets,
			final TransferJobConfiguration.CompatibilityPolicy policy, final List<String> warnings) {
		if (sourceDialect == null || sourceDialect.getProductName() == null
				|| sourceDialect.getProductName().equals(targetDialect.getProductName())) {
			return;
		}
		final var counts = new java.util.LinkedHashMap<String, Integer>();
		final var columns = new ArrayList<String[]>();
		boolean any = false;
		for (final Table table : targets.values()) {
			any |= table.getCollation() != null || table.getCharacterSet() != null;
			table.setCollation(null);
			table.setCharacterSet(null);
			for (final Column column : table.getColumns()) {
				any |= column.getCharacterSet() != null;
				column.setCharacterSet(null);
				final String collation = column.getCollation();
				if (collation == null || collation.isEmpty()) {
					continue;
				}
				any = true;
				counts.merge(collation, 1, Integer::sum);
				columns.add(new String[] { table.getName() + "." + column.getName(), collation });
				column.setCollation(null);
			}
		}
		if (!any) {
			return;
		}
		final String common = counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
				.orElse(null);
		final var others = columns.stream().filter(column -> !column[1].equals(common))
				.map(column -> column[0] + " (" + column[1] + ")").toList();
		final String message = TransferSchemaChangeChecks.COLLATION + " Source collations"
				+ (common == null ? "" : " (most columns: " + common + ")") + " are not carried to "
				+ targetDialect.getProductName()
				+ ": the target database default decides comparisons, sorting and unique checks, such as case and accent sensitivity."
				+ (others.isEmpty() ? " Check that the target default matches the source."
						: " Columns with another collation: "
								+ String.join(", ", others.subList(0, Math.min(20, others.size())))
								+ (others.size() > 20 ? " and " + (others.size() - 20) + " more" : "")
								+ ". Set an equivalent collation on the target for them before applications rely on it.");
		if (others.isEmpty()) {
			warnings.add(message);
		} else {
			TransferSchemaPreparation.compatibility(policy, warnings, message);
		}
	}

	/**
	 * Source computed columns of {@code table} that {@link #apply} creates as
	 * regular columns, by source name. The copy writes their source values.
	 */
	static List<String> unresolvedComputed(final Table table, final Dialect sourceDialect, final Dialect targetDialect,
			final TransferJobConfiguration.DefaultConversion settings) {
		final var names = new ArrayList<String>();
		if (sourceDialect == null || sourceDialect.getProductName() == null
				|| sourceDialect.getProductName().equals(targetDialect.getProductName())) {
			return names;
		}
		final var mappings = settings == null
				? List.<com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping>of()
				: settings.mappings();
		final List<Column> columns = new ArrayList<>(table.getColumns());
		for (final Column column : columns) {
			if (column.getFormula() != null && !column.getFormula().isBlank() && !CheckConditionMigration
					.convertValue(column.getFormula(), columns, sourceDialect, targetDialect, mappings).converted()) {
				names.add(column.getName());
			}
		}
		return names;
	}
}
