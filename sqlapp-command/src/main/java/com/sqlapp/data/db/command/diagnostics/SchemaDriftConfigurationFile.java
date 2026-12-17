/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;

import tools.jackson.databind.JsonNode;

/**
 * Reads the YAML configuration of the schema drift match check.
 *
 * <pre>
 * expectedSchemaFile: schema/expected.xml
 * actualSchemaFile: build/actual.xml   # omit to read the database of the command's data source
 * reportFile: reports/schema-drift.json
 * markdownReportFile: reports/schema-drift.md
 * sarifReportFile: reports/schema-drift.sarif
 * databaseProduct: PostgreSQL          # only when an input does not record it
 * databaseVersion: "16"
 * policy:
 *   failOnSeverity: ERROR              # INFO, WARNING, ERROR or NONE
 *   failOnIndeterminate: false
 *   ruleSeverities:
 *     DRIFT002: ERROR
 *   suppressions:
 *     - id: dba-monitoring-index
 *       ruleId: DRIFT002
 *       target: { catalog: null, schema: public, type: INDEX, parent: orders, name: ix_orders_monitoring }
 *       reason: Index added by the DBA team for monitoring
 * </pre>
 *
 * Connection settings are never read from this file; a live database is given
 * as the command's data source. Relative paths are resolved against the
 * directory of the configuration file, and unknown keys are errors.
 */
public final class SchemaDriftConfigurationFile {
	private static final Set<String> ROOT_KEYS = Set.of("expectedSchemaFile", "actualSchemaFile", "reportFile",
			"markdownReportFile", "sarifReportFile", "databaseProduct", "databaseVersion", "policy", "inputNotes");

	private static final String WHAT = "Schema drift configuration";

	private SchemaDriftConfigurationFile() {
	}

	/** Configuration read from a file. Paths are absolute or {@code null}. */
	public record Configuration(File expectedSchemaFile, File actualSchemaFile, File reportFile,
			File markdownReportFile, File sarifReportFile, String databaseProduct, String databaseVersion,
			DiagnosticPolicy policy, List<String> inputNotes) {
		public Configuration {
			inputNotes = List.copyOf(inputNotes);
		}
	}

	/** Reads a configuration file. */
	public static Configuration read(final File file) {
		final JsonNode root = DdlRiskConfigurationFile.parse(file, WHAT);
		final List<String> errors = new ArrayList<>();
		if (root == null || !root.isObject()) {
			throw new DiagnosticConfigurationException(WHAT + " must be a mapping: " + file);
		}
		DdlRiskConfigurationFile.unknownKeys(root, ROOT_KEYS, "", errors);
		final File base = file.getAbsoluteFile().getParentFile();
		final File expected = DdlRiskConfigurationFile.path(root, "expectedSchemaFile", base, true, errors);
		final File actual = DdlRiskConfigurationFile.path(root, "actualSchemaFile", base, false, errors);
		final File report = DdlRiskConfigurationFile.path(root, "reportFile", base, false, errors);
		final File markdown = DdlRiskConfigurationFile.path(root, "markdownReportFile", base, false, errors);
		final File sarif = DdlRiskConfigurationFile.path(root, "sarifReportFile", base, false, errors);
		final String product = DdlRiskConfigurationFile.scalar(root, "databaseProduct", "", errors);
		final String version = DdlRiskConfigurationFile.scalar(root, "databaseVersion", "", errors);
		DiagnosticPolicy policy = DiagnosticPolicy.DEFAULT;
		final JsonNode policyNode = root.get("policy");
		if (policyNode != null && !policyNode.isNull()) {
			policy = DdlRiskConfigurationFile.policy(policyNode, "policy", errors).policy();
		}
		final List<String> notes = DdlRiskConfigurationFile.texts(root, "inputNotes", errors);
		DdlRiskConfigurationFile.fail(errors, file, WHAT);
		return new Configuration(expected, actual, report, markdown, sarif, product, version, policy, notes);
	}
}
