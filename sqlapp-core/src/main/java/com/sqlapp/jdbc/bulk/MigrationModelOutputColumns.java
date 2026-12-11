/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;

import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Complete declared-column validation shared by model executors. Compare the
 * labels collected from the stage before putting them in a map, which can hide
 * duplicate labels. Column order is not a contract: publication names columns
 * explicitly. Engines choose whether label matching is case sensitive.
 */
public final class MigrationModelOutputColumns {

	private MigrationModelOutputColumns() {
	}

	/**
	 * Copies declared columns into an empty Schema table, retaining declaration
	 * order, type, length, scale and nullability. Keys remain a dialect decision:
	 * some engines validate logical keys without creating physical constraints.
	 */
	public static void populate(final MigrationModel model, final Table table) {
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(table, "table");
		if (!table.getColumns().isEmpty()) {
			throw new IllegalArgumentException("Model output table must have no columns: " + table.getName());
		}
		for (var column : model.columns()) {
			table.getColumns().add(new Column(column.name()).setDataType(column.dataType())
					.setLength(column.length()).setScale(column.scale()).setNullable(!column.notNull()));
		}
	}

	/**
	 * Rejects missing, undeclared and duplicate output labels. Models without
	 * declared columns have no complete output contract and are left unchanged.
	 * This validates names only; type, value and key checks remain engine-owned.
	 */
	public static void validate(final MigrationModel model, final List<String> actual,
			final boolean caseSensitive) {
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(actual, "actual");
		actual.forEach(label -> Objects.requireNonNull(label, "output label"));
		if (!model.hasDeclaredColumns()) {
			return;
		}
		final BiPredicate<String, String> matches = caseSensitive ? String::equals : String::equalsIgnoreCase;
		final List<String> declared = model.columns().stream().map(column -> column.name()).toList();
		final List<String> missing = declared.stream()
				.filter(name -> actual.stream().noneMatch(label -> matches.test(name, label))).toList();
		final List<String> undeclared = actual.stream()
				.filter(label -> declared.stream().noneMatch(name -> matches.test(name, label))).toList();
		final List<String> duplicates = new ArrayList<>();
		for (int i = 0; i < actual.size(); i++) {
			final String label = actual.get(i);
			if (actual.stream().filter(other -> matches.test(label, other)).count() > 1
					&& !duplicates.contains(label)) {
				duplicates.add(label);
			}
		}
		if (!missing.isEmpty() || !undeclared.isEmpty() || !duplicates.isEmpty()) {
			throw new IllegalArgumentException("Query columns of model " + model.name()
					+ " do not match the declared columns." + (missing.isEmpty() ? "" : " Missing: " + missing + ".")
					+ (undeclared.isEmpty() ? "" : " Not declared: " + undeclared + ".")
					+ (duplicates.isEmpty() ? "" : " Duplicated: " + duplicates + "."));
		}
	}
}
