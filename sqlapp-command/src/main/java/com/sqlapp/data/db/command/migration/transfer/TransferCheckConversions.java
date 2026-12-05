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
}
