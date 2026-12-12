/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.schemas.EqualsHandler;

/**
 * Options of the schema drift match check.
 *
 * @param policy          severity overrides, suppressions and failure
 *                        conditions
 * @param databaseProduct product for inputs that do not record it, or
 *                        {@code null}
 * @param databaseVersion version for inputs that do not record it, or
 *                        {@code null}
 * @param equalsHandler   handler of the schema diff, or {@code null} for
 *                        {@link com.sqlapp.data.schemas.DefaultSchemaEqualsHandler}
 * @param inputNotes      statements of the caller about the inputs, recorded
 *                        in the coverage
 */
public record SchemaDriftOptions(DiagnosticPolicy policy, String databaseProduct, String databaseVersion,
		EqualsHandler equalsHandler, List<String> inputNotes) {

	public SchemaDriftOptions {
		Objects.requireNonNull(policy, "policy");
		databaseProduct = blankToNull(databaseProduct);
		databaseVersion = blankToNull(databaseVersion);
		inputNotes = List.copyOf(inputNotes);
	}

	public static SchemaDriftOptions defaults() {
		return new SchemaDriftOptions(DiagnosticPolicy.DEFAULT, null, null, null, List.of());
	}

	public SchemaDriftOptions withPolicy(final DiagnosticPolicy value) {
		return new SchemaDriftOptions(value, databaseProduct, databaseVersion, equalsHandler, inputNotes);
	}

	public SchemaDriftOptions withDatabase(final String product, final String version) {
		return new SchemaDriftOptions(policy, product, version, equalsHandler, inputNotes);
	}

	public SchemaDriftOptions withEqualsHandler(final EqualsHandler value) {
		return new SchemaDriftOptions(policy, databaseProduct, databaseVersion, value, inputNotes);
	}

	public SchemaDriftOptions withInputNotes(final List<String> value) {
		return new SchemaDriftOptions(policy, databaseProduct, databaseVersion, equalsHandler, value);
	}

	private static String blankToNull(final String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}
}
