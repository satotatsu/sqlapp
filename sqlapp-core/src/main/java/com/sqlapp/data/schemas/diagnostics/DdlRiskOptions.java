/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.schemas.EqualsHandler;

/**
 * Options of {@link DdlRiskAnalyzer}. The defaults need nothing but the two
 * Schema models when they record the database product and version.
 *
 * @param policy          severity overrides, suppressions and failure
 *                        conditions
 * @param databaseProduct product applied to both inputs, required when the
 *                        inputs do not record it
 * @param databaseVersion version applied to both inputs, required when the
 *                        inputs do not record it
 * @param equalsHandler   equals handler of the schema diff, or {@code null} for
 *                        the default
 *                        {@link com.sqlapp.data.schemas.DefaultSchemaEqualsHandler}
 * @param sqlFiles        hand-written SQL files to list as not analyzed
 * @param inputNotes      caller statements about the selection and completeness
 *                        of the inputs
 * @param liveData        opt-in live-data checks, or {@code null} to run none
 */
public record DdlRiskOptions(DiagnosticPolicy policy, String databaseProduct, String databaseVersion,
		EqualsHandler equalsHandler, List<String> sqlFiles, List<String> inputNotes, LiveDataOptions liveData) {

	public DdlRiskOptions {
		Objects.requireNonNull(policy, "policy");
		databaseProduct = blankToNull(databaseProduct);
		databaseVersion = blankToNull(databaseVersion);
		sqlFiles = List.copyOf(sqlFiles);
		inputNotes = List.copyOf(inputNotes);
	}

	/** @return options with the default policy and nothing else set */
	public static DdlRiskOptions defaults() {
		return new DdlRiskOptions(DiagnosticPolicy.DEFAULT, null, null, null, List.of(), List.of(), null);
	}

	public DdlRiskOptions withPolicy(final DiagnosticPolicy value) {
		return new DdlRiskOptions(value, databaseProduct, databaseVersion, equalsHandler, sqlFiles, inputNotes,
				liveData);
	}

	public DdlRiskOptions withDatabase(final String product, final String version) {
		return new DdlRiskOptions(policy, product, version, equalsHandler, sqlFiles, inputNotes, liveData);
	}

	public DdlRiskOptions withEqualsHandler(final EqualsHandler value) {
		return new DdlRiskOptions(policy, databaseProduct, databaseVersion, value, sqlFiles, inputNotes, liveData);
	}

	public DdlRiskOptions withSqlFiles(final List<String> value) {
		return new DdlRiskOptions(policy, databaseProduct, databaseVersion, equalsHandler, value, inputNotes, liveData);
	}

	public DdlRiskOptions withInputNotes(final List<String> value) {
		return new DdlRiskOptions(policy, databaseProduct, databaseVersion, equalsHandler, sqlFiles, value, liveData);
	}

	/** @return options that also run the live-data checks */
	public DdlRiskOptions withLiveData(final LiveDataOptions value) {
		return new DdlRiskOptions(policy, databaseProduct, databaseVersion, equalsHandler, sqlFiles, inputNotes, value);
	}

	private static String blankToNull(final String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}
}
