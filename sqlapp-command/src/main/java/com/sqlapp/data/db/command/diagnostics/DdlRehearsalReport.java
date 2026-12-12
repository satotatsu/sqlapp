/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementResult;

/**
 * JSON, Markdown and console text of a DDL rehearsal. The reports keep the SQL
 * text of every statement but never the JDBC URL or credentials.
 */
public final class DdlRehearsalReport {

	public static final String ARTIFACT_TYPE = "sqlapp.ddl-rehearsal-report";

	public static final int FORMAT_VERSION = 1;

	public static final String NOTICE = "A rehearsal shows that the statements ran on the recorded product and "
			+ "version with empty tables. It does not show lock times, performance or failures that depend on "
			+ "existing rows.";

	private DdlRehearsalReport() {
	}

	/**
	 * Inputs of a run. Any value can be {@code null}.
	 */
	public record Inputs(File beforeSchemaFile, String beforeSha256, File afterSchemaFile, String afterSha256,
			List<File> sqlFiles, List<String> sqlSha256) {
		public static final Inputs NONE = new Inputs(null, null, null, null, List.of(), List.of());
	}

	public static String toJson(final DdlRehearsalResult result, final Inputs inputs, final Instant generatedAt) {
		final Map<String, Object> map = envelope(inputs, generatedAt);
		map.put("executionStatus", "COMPLETED");
		map.put("status", result.status().name());
		map.put("reason", result.reason());
		map.put("policyPassed", result.policyPassed());
		map.put("evidence", result.evidence().name());
		final Map<String, Object> database = new LinkedHashMap<>();
		database.put("productName", result.database().productName());
		database.put("productVersion", result.database().productVersion());
		database.put("rehearsedAt", result.database().rehearsedAt());
		database.put("warnings", result.database().warnings());
		map.put("database", database);
		map.put("setup", statements(result.setup()));
		map.put("statements", statements(result.statements()));
		map.put("drift", result.drift() == null ? null
				: SchemaDriftReport.toMap(result.drift(), SchemaDriftReport.Inputs.NONE, generatedAt));
		map.put("createdSchemas", result.createdSchemas());
		map.put("cleanup", result.cleanup().name());
		map.put("cleanupMessage", result.cleanupMessage());
		return DdlRiskReport.write(map);
	}

	public static String failureJson(final FailureKind kind, final String stage, final String message,
			final Inputs inputs, final Instant generatedAt) {
		final Map<String, Object> map = envelope(inputs, generatedAt);
		map.put("executionStatus", "FAILED");
		map.put("failureKind", kind.name());
		map.put("stage", stage);
		map.put("message", message);
		return DdlRiskReport.write(map);
	}

	private static Map<String, Object> envelope(final Inputs inputs, final Instant generatedAt) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("artifactType", ARTIFACT_TYPE);
		map.put("formatVersion", FORMAT_VERSION);
		map.put("generatedAt", generatedAt.toString());
		map.put("producerVersion", DdlRiskReport.producerVersion());
		map.put("notice", NOTICE);
		final Map<String, Object> files = new LinkedHashMap<>();
		files.put("beforeSchemaFile", DdlRiskReport.file(inputs.beforeSchemaFile(), inputs.beforeSha256()));
		files.put("afterSchemaFile", DdlRiskReport.file(inputs.afterSchemaFile(), inputs.afterSha256()));
		final List<Map<String, Object>> sql = new ArrayList<>();
		for (int i = 0; i < inputs.sqlFiles().size(); i++) {
			sql.add(DdlRiskReport.file(inputs.sqlFiles().get(i), inputs.sqlSha256().get(i)));
		}
		files.put("sqlFiles", sql);
		map.put("inputs", files);
		return map;
	}

	private static List<Map<String, Object>> statements(final List<StatementResult> list) {
		final List<Map<String, Object>> result = new ArrayList<>();
		for (final StatementResult statement : list) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("index", statement.index());
			value.put("source", statement.source());
			value.put("outcome", statement.outcome().name());
			value.put("sql", statement.sql());
			value.put("sqlState", statement.sqlState());
			value.put("message", statement.message());
			value.put("elapsedMillis", statement.elapsedMillis());
			result.add(value);
		}
		return result;
	}

	public static String toMarkdown(final DdlRehearsalResult result) {
		final StringBuilder md = new StringBuilder();
		md.append("# DDL rehearsal\n\n");
		md.append("- Status: **").append(result.status()).append("**").append(result.policyPassed() ? "" : " (policy failed)")
				.append("\n");
		md.append("- Reason: ").append(result.reason()).append("\n");
		md.append("- Database: ").append(result.database().productName()).append(" ")
				.append(result.database().productVersion()).append("\n");
		for (final String warning : result.database().warnings()) {
			md.append("- Warning: ").append(warning).append("\n");
		}
		md.append("- Statements: ").append(result.statements().size()).append(" (setup ")
				.append(result.setup().size()).append(")\n");
		md.append("- Cleanup: ").append(result.cleanup())
				.append(result.cleanupMessage() != null ? " - " + result.cleanupMessage() : "").append("\n\n");
		md.append("> ").append(NOTICE).append("\n\n");
		final StatementResult failed = failure(result);
		if (failed != null) {
			md.append("## First failing statement\n\n");
			md.append("- Source: ").append(failed.source()).append(" (#").append(failed.index()).append(")\n");
			md.append("- SQLState: ").append(failed.sqlState()).append("\n");
			md.append("- Message: ").append(failed.message()).append("\n\n");
			md.append("```sql\n").append(failed.sql()).append("\n```\n\n");
		}
		if (result.drift() != null) {
			md.append("## Comparison with the schema after the change\n\n");
			md.append(SchemaDriftReport.toMarkdown(result.drift()).replaceAll("(?m)^#", "##")).append("\n");
		}
		return md.toString();
	}

	private static StatementResult failure(final DdlRehearsalResult result) {
		for (final List<StatementResult> list : List.of(result.setup(), result.statements())) {
			for (final StatementResult statement : list) {
				if (statement.outcome() == DdlRehearsalResult.StatementOutcome.FAILED) {
					return statement;
				}
			}
		}
		return null;
	}

	public static String toText(final DdlRehearsalResult result) {
		final StringBuilder text = new StringBuilder();
		text.append("DDL rehearsal: ").append(result.status()).append(" on ").append(result.database().productName())
				.append(" ").append(result.database().productVersion()).append(". ").append(result.reason());
		final StatementResult failed = failure(result);
		if (failed != null) {
			text.append(System.lineSeparator()).append("  Failed: ").append(failed.source()).append(": ")
					.append(failed.sql());
		}
		text.append(System.lineSeparator()).append("  Cleanup: ").append(result.cleanup());
		return text.toString();
	}
}
