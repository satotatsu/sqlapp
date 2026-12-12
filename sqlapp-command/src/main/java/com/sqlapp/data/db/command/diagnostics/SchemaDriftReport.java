/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticRule;
import com.sqlapp.data.diagnostics.DiagnosticScope;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.ExecutionStatus;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.diagnostics.FingerprintBuilder;
import com.sqlapp.data.diagnostics.RuleEvaluation;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.schemas.diagnostics.OutOfScopeReason;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftItem;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftItemKind;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftResult;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftSummary;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON, Markdown and console forms of a schema drift result. The JSON report
 * uses the envelope and fingerprint rules of {@link DdlRiskReport}.
 * {@code RISK_DETECTED} outcomes are shown as "drift detected".
 */
public final class SchemaDriftReport {
	/** Artifact type of the JSON report. */
	public static final String ARTIFACT_TYPE = "sqlapp.schema-drift-report";
	/** Current JSON format version. */
	public static final int FORMAT_VERSION = 1;
	/** Statement printed in every form of the report. */
	public static final String NOTICE = "This report is not a guarantee that the database matches its Schema. It "
			+ "lists what the rules compared, what they could not decide and what was out of scope; expression "
			+ "text was not normalized by a database.";

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private SchemaDriftReport() {
	}

	/**
	 * Inputs of a run. Any value can be {@code null}. For a live database the
	 * actual file is {@code null} and the database is described by product,
	 * version and time of reading; the URL and credentials are never recorded.
	 */
	public record Inputs(File expectedSchemaFile, String expectedSha256, File actualSchemaFile, String actualSha256,
			File configurationFile, String configurationSha256, String actualSource, String actualReadAt) {
		public static final Inputs NONE = new Inputs(null, null, null, null, null, null, null, null);
	}

	/** Value of {@code actualSource} for an actual Schema XML file. */
	public static final String SOURCE_FILE = "SCHEMA_XML";
	/** Value of {@code actualSource} for metadata read from a database. */
	public static final String SOURCE_DATABASE = "DATABASE_METADATA";

	// ------------------------------------------------------------------ JSON

	public static String toJson(final SchemaDriftResult result, final Inputs inputs, final Instant generatedAt) {
		return DdlRiskReport.write(toMap(result, inputs, generatedAt));
	}

	/** Report of a run that failed before the check completed. */
	public static String failureJson(final FailureKind kind, final String stage, final String message,
			final Inputs inputs, final Instant generatedAt) {
		final Map<String, Object> map = envelope(inputs, generatedAt);
		map.put("execution", DdlRiskReport.execution(ExecutionStatus.FAILED, kind, stage, message));
		map.put("policyPassed", null);
		return DdlRiskReport.write(DdlRiskReport.withFingerprint(map));
	}

	public static Map<String, Object> toMap(final SchemaDriftResult result, final Inputs inputs,
			final Instant generatedAt) {
		final Map<String, Object> map = envelope(inputs, generatedAt);
		map.put("execution", DdlRiskReport.execution(ExecutionStatus.COMPLETED,
				result.policyPassed() ? null : FailureKind.POLICY_FAILED, null, null));
		map.put("policyPassed", result.policyPassed());
		map.put("policyReasons", result.policyResult().reasons());
		map.put("configurationFingerprint", configurationFingerprint(result));
		map.put("ruleset", ruleset(result));
		final Map<String, Object> database = new LinkedHashMap<>();
		database.put("product", result.database().product());
		database.put("expectedVersion", result.database().expectedVersion());
		database.put("actualVersion", result.database().actualVersion());
		database.put("source", result.database().source());
		map.put("database", database);
		map.put("policy", DdlRiskReport.policy(result.policy()));
		final Map<String, Object> coverage = new LinkedHashMap<>();
		coverage.put("checkedObjectTypes", result.coverage().checkedObjectTypes());
		coverage.put("uncheckedCategories", result.coverage().uncheckedCategories());
		coverage.put("expressionComparison", result.coverage().expressionComparison());
		coverage.put("inputNotes", result.coverage().inputNotes());
		map.put("coverage", coverage);
		map.put("summary", summary(result.summary()));
		final List<Object> items = new ArrayList<>();
		for (final SchemaDriftItem item : result.items()) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("itemId", item.itemId());
			value.put("kind", item.kind().name());
			value.put("target", DdlRiskReport.target(item.target()));
			value.put("actualTarget", item.actualTarget() == null ? null : DdlRiskReport.target(item.actualTarget()));
			value.put("scope", item.scope().name());
			value.put("outOfScopeReason", item.outOfScopeReason() == null ? null : item.outOfScopeReason().name());
			value.put("differingProperties", item.differingProperties());
			value.put("note", item.note());
			items.add(value);
		}
		map.put("items", items);
		final List<Object> evaluations = new ArrayList<>();
		for (final RuleEvaluation evaluation : result.evaluations()) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("ruleId", evaluation.ruleId());
			value.put("ruleVersion", evaluation.ruleVersion());
			value.put("itemId", evaluation.changeId());
			value.put("outcome", evaluation.outcome().name());
			value.put("evidence", evaluation.evidence().name());
			value.put("findingIds", evaluation.findingIds());
			value.put("note", evaluation.note());
			evaluations.add(value);
		}
		map.put("evaluations", evaluations);
		final List<Object> findings = new ArrayList<>();
		final Set<String> suggestedIds = new HashSet<>();
		result.policy().suppressions().forEach(suppression -> suggestedIds.add(suppression.id()));
		for (final DiagnosticFinding finding : result.findings()) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("findingId", finding.id());
			value.put("ruleId", finding.ruleId());
			value.put("itemId", finding.changeId());
			value.put("target", DdlRiskReport.target(finding.target()));
			value.put("defaultSeverity", finding.defaultSeverity().name());
			value.put("effectiveSeverity", finding.effectiveSeverity().name());
			value.put("evidence", finding.evidence().name());
			value.put("reason", finding.reason());
			value.put("action", finding.action());
			value.put("differences", new LinkedHashMap<>(finding.provenance()));
			value.put("suppressed", finding.isSuppressed());
			value.put("suppressionId", finding.isSuppressed() ? finding.suppression().id() : null);
			value.put("suppressionReason", finding.isSuppressed() ? finding.suppression().reason() : null);
			value.put("suppressionSnippet",
					finding.isSuppressed() ? null : DdlRiskReport.suppressionYaml(finding, suggestedIds));
			findings.add(value);
		}
		map.put("findings", findings);
		final List<Object> diagnostics = new ArrayList<>();
		for (final ConfigurationDiagnostic diagnostic : result.configurationDiagnostics()) {
			final Map<String, Object> value = new LinkedHashMap<>();
			value.put("code", diagnostic.code());
			value.put("severity", diagnostic.severity().name());
			value.put("message", diagnostic.message());
			value.put("suppressionId", diagnostic.suppressionId());
			diagnostics.add(value);
		}
		map.put("configurationDiagnostics", diagnostics);
		return DdlRiskReport.withFingerprint(map);
	}

	private static Map<String, Object> envelope(final Inputs inputs, final Instant generatedAt) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("artifactType", ARTIFACT_TYPE);
		map.put("formatVersion", FORMAT_VERSION);
		map.put("generatedAt", generatedAt.toString());
		map.put("producerVersion", DdlRiskReport.producerVersion());
		map.put("notice", NOTICE);
		final Map<String, Object> files = new LinkedHashMap<>();
		files.put("expectedSchemaFile", DdlRiskReport.file(inputs.expectedSchemaFile(), inputs.expectedSha256()));
		files.put("actualSource", inputs.actualSource());
		files.put("actualSchemaFile", DdlRiskReport.file(inputs.actualSchemaFile(), inputs.actualSha256()));
		files.put("actualReadAt", inputs.actualReadAt());
		files.put("configurationFile",
				DdlRiskReport.file(inputs.configurationFile(), inputs.configurationSha256()));
		map.put("inputs", files);
		return map;
	}

	private static Map<String, Object> ruleset(final SchemaDriftResult result) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("id", result.rulesetId());
		map.put("version", result.rulesetVersion());
		final List<Object> rules = new ArrayList<>();
		for (final DiagnosticRule rule : result.rules()) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", rule.id());
			item.put("version", rule.version());
			item.put("defaultSeverity", rule.defaultSeverity().name());
			item.put("title", rule.title());
			rules.add(item);
		}
		map.put("rules", rules);
		return map;
	}

	private static Map<String, Object> summary(final SchemaDriftSummary summary) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("items", summary.items());
		map.put("inScopeItems", summary.inScopeItems());
		map.put("outOfScopeItems", summary.outOfScopeItems());
		final Map<String, Object> kinds = new LinkedHashMap<>();
		for (final SchemaDriftItemKind kind : SchemaDriftItemKind.values()) {
			kinds.put(kind.name(), summary.inScopeItemsByKind().getOrDefault(kind, 0));
		}
		map.put("inScopeItemsByKind", kinds);
		final Map<String, Object> reasons = new LinkedHashMap<>();
		for (final OutOfScopeReason reason : OutOfScopeReason.values()) {
			reasons.put(reason.name(), summary.outOfScopeByReason().getOrDefault(reason, 0));
		}
		map.put("outOfScopeByReason", reasons);
		map.put("ruleEvaluations", summary.ruleEvaluations());
		final Map<String, Object> outcomes = new LinkedHashMap<>();
		for (final RuleOutcome outcome : RuleOutcome.values()) {
			outcomes.put(outcome.name(), summary.outcomes().getOrDefault(outcome, 0));
		}
		map.put("outcomes", outcomes);
		map.put("findings", summary.findings());
		final Map<String, Object> severities = new LinkedHashMap<>();
		for (final DiagnosticSeverity severity : DiagnosticSeverity.values()) {
			severities.put(severity.name(), summary.unsuppressedFindingsBySeverity().getOrDefault(severity, 0));
		}
		map.put("unsuppressedFindingsBySeverity", severities);
		map.put("suppressedFindings", summary.suppressedFindings());
		map.put("unusedSuppressions", summary.unusedSuppressions());
		map.put("configurationDiagnostics", summary.configurationDiagnostics());
		return map;
	}

	private static String configurationFingerprint(final SchemaDriftResult result) {
		final FingerprintBuilder builder = new FingerprintBuilder();
		builder.add(result.rulesetId()).add((long) result.rulesetVersion());
		builder.add(result.database().product());
		DdlRiskReport.fingerprint(builder, DdlRiskReport.policy(result.policy()));
		DdlRiskReport.fingerprint(builder, result.coverage().inputNotes());
		return builder.sha256();
	}

	/**
	 * Reads a JSON report and verifies its type, format version and fingerprint.
	 *
	 * @throws IllegalArgumentException when the report is invalid or was changed
	 */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> read(final String json) {
		final Map<String, Object> map;
		try {
			map = MAPPER.readValue(json, LinkedHashMap.class);
		} catch (final JacksonException e) {
			throw new IllegalArgumentException("Schema drift report is not valid JSON: " + e.getOriginalMessage(), e);
		}
		if (!ARTIFACT_TYPE.equals(map.get("artifactType"))) {
			throw new IllegalArgumentException("Not a schema drift report: artifactType " + map.get("artifactType"));
		}
		if (!Integer.valueOf(FORMAT_VERSION).equals(map.get("formatVersion"))) {
			throw new IllegalArgumentException("Unsupported schema drift report formatVersion "
					+ map.get("formatVersion") + "; supported: " + FORMAT_VERSION);
		}
		final Object stored = map.get("reportFingerprint");
		if (!(stored instanceof String) || !stored.equals(DdlRiskReport.fingerprint(map))) {
			throw new IllegalArgumentException("Schema drift report fingerprint mismatch: the report was changed");
		}
		return map;
	}

	// ------------------------------------------------------------------ text

	/** Short console summary. */
	public static String toText(final SchemaDriftResult result) {
		final SchemaDriftSummary summary = result.summary();
		final String nl = System.lineSeparator();
		final StringBuilder builder = new StringBuilder();
		builder.append("Schema drift match check (").append(result.rulesetId()).append(" v")
				.append(result.rulesetVersion()).append(", ").append(result.database().product()).append(")")
				.append(nl);
		builder.append("  policy: ").append(result.policyPassed() ? "PASSED" : "FAILED");
		if (!result.policyPassed()) {
			builder.append(" - ").append(String.join("; ", result.policyResult().reasons()));
		}
		builder.append(nl);
		builder.append("  objects: ").append(summary.items()).append(" (matched ")
				.append(summary.inScopeItemsByKind().get(SchemaDriftItemKind.MATCHED)).append(", different ")
				.append(summary.inScopeItemsByKind().get(SchemaDriftItemKind.DIFFERENT)).append(", missing ")
				.append(summary.inScopeItemsByKind().get(SchemaDriftItemKind.MISSING)).append(", extra ")
				.append(summary.inScopeItemsByKind().get(SchemaDriftItemKind.EXTRA)).append(", name differs ")
				.append(summary.inScopeItemsByKind().get(SchemaDriftItemKind.NAME_DIFFERS)).append(", out of scope ")
				.append(summary.outOfScopeItems()).append(')').append(nl);
		builder.append("  rule evaluations: ").append(summary.ruleEvaluations()).append(" (drift ")
				.append(summary.outcomes().get(RuleOutcome.RISK_DETECTED)).append(", no drift detected ")
				.append(summary.outcomes().get(RuleOutcome.NO_RISK_DETECTED)).append(", indeterminate ")
				.append(summary.outcomes().get(RuleOutcome.INDETERMINATE)).append(')').append(nl);
		builder.append("  findings: ").append(summary.findings()).append(" (error ")
				.append(summary.unsuppressedFindingsBySeverity().get(DiagnosticSeverity.ERROR)).append(", warning ")
				.append(summary.unsuppressedFindingsBySeverity().get(DiagnosticSeverity.WARNING)).append(", info ")
				.append(summary.unsuppressedFindingsBySeverity().get(DiagnosticSeverity.INFO)).append(", suppressed ")
				.append(summary.suppressedFindings()).append(')').append(nl);
		if (summary.configurationDiagnostics() > 0) {
			builder.append("  configuration diagnostics: ").append(summary.configurationDiagnostics()).append(nl);
		}
		for (final DiagnosticFinding finding : result.findings()) {
			builder.append("  ").append(finding.isSuppressed() ? "suppressed " : "").append(finding.effectiveSeverity())
					.append(' ').append(finding.ruleId()).append(' ').append(finding.target().displayName())
					.append(": ").append(finding.reason()).append(nl);
		}
		builder.append("  ").append(NOTICE).append(nl);
		return builder.toString();
	}

	/** Markdown report for review. Matched objects are counted, not listed. */
	public static String toMarkdown(final SchemaDriftResult result) {
		final SchemaDriftSummary summary = result.summary();
		final String nl = "\n";
		final StringBuilder md = new StringBuilder();
		md.append("# Schema drift match check").append(nl).append(nl);
		md.append("> ").append(NOTICE).append(nl).append(nl);
		md.append("- Policy: **").append(result.policyPassed() ? "PASSED" : "FAILED").append("**");
		if (!result.policyPassed()) {
			md.append(" — ").append(DdlRiskReport.escape(String.join("; ", result.policyResult().reasons())));
		}
		md.append(nl);
		md.append("- Database: ").append(DdlRiskReport.escape(result.database().product())).append(" (expected ")
				.append(DdlRiskReport.escape(String.valueOf(result.database().expectedVersion())))
				.append(", actual ").append(DdlRiskReport.escape(String.valueOf(result.database().actualVersion())))
				.append(')').append(nl);
		md.append("- Ruleset: ").append(DdlRiskReport.escape(result.rulesetId())).append(" v")
				.append(result.rulesetVersion()).append(nl);
		md.append("- Policy settings: failOnSeverity ").append(result.policy().failOnSeverity())
				.append(", failOnIndeterminate ").append(result.policy().failOnIndeterminate()).append(nl);
		md.append(nl).append("## Summary").append(nl).append(nl);
		md.append("| Item | Count |").append(nl).append("|---|---:|").append(nl);
		DdlRiskReport.row(md, "Compared objects", summary.items());
		for (final SchemaDriftItemKind kind : SchemaDriftItemKind.values()) {
			DdlRiskReport.row(md, "In scope: " + kind, summary.inScopeItemsByKind().getOrDefault(kind, 0));
		}
		DdlRiskReport.row(md, "Out of scope", summary.outOfScopeItems());
		DdlRiskReport.row(md, "Rule evaluations", summary.ruleEvaluations());
		DdlRiskReport.row(md, "Drift detected", summary.outcomes().getOrDefault(RuleOutcome.RISK_DETECTED, 0));
		DdlRiskReport.row(md, "No drift detected", summary.outcomes().getOrDefault(RuleOutcome.NO_RISK_DETECTED, 0));
		DdlRiskReport.row(md, "Indeterminate", summary.outcomes().getOrDefault(RuleOutcome.INDETERMINATE, 0));
		for (final DiagnosticSeverity severity : DiagnosticSeverity.values()) {
			DdlRiskReport.row(md, "Unsuppressed " + severity,
					summary.unsuppressedFindingsBySeverity().getOrDefault(severity, 0));
		}
		DdlRiskReport.row(md, "Suppressed findings", summary.suppressedFindings());
		DdlRiskReport.row(md, "Unused suppressions", summary.unusedSuppressions());
		md.append(nl).append("## Findings").append(nl).append(nl);
		if (result.findings().isEmpty()) {
			md.append("No drift was detected by the recorded rules.").append(nl);
		}
		final Set<String> usedIds = new HashSet<>();
		result.policy().suppressions().forEach(suppression -> usedIds.add(suppression.id()));
		for (final DiagnosticFinding finding : result.findings()) {
			md.append("### ").append(DdlRiskReport.escape(finding.id())).append(' ')
					.append(DdlRiskReport.escape(finding.ruleId())).append(' ').append(finding.effectiveSeverity());
			if (finding.effectiveSeverity() != finding.defaultSeverity()) {
				md.append(" (default ").append(finding.defaultSeverity()).append(')');
			}
			md.append(nl).append(nl);
			md.append("- Target: ").append(DdlRiskReport.escape(finding.target().displayName())).append(nl);
			md.append("- Reason: ").append(DdlRiskReport.escape(finding.reason())).append(nl);
			md.append("- Action: ").append(DdlRiskReport.escape(finding.action())).append(nl);
			if (finding.isSuppressed()) {
				md.append("- Suppressed by ").append(DdlRiskReport.escape(finding.suppression().id())).append(": ")
						.append(DdlRiskReport.escape(finding.suppression().reason())).append(nl);
			} else {
				md.append(nl).append("To accept this drift, add under `policy.suppressions` and fill in the reason:")
						.append(nl).append(nl);
				DdlRiskReport.fence(md, "yaml", DdlRiskReport.suppressionYaml(finding, usedIds));
			}
			md.append(nl);
		}
		final Map<String, SchemaDriftItem> items = new LinkedHashMap<>();
		result.items().forEach(item -> items.put(item.itemId(), item));
		md.append("## Indeterminate").append(nl).append(nl);
		final List<RuleEvaluation> indeterminate = result.evaluations().stream()
				.filter(evaluation -> evaluation.outcome() == RuleOutcome.INDETERMINATE).toList();
		if (indeterminate.isEmpty()) {
			md.append("None.").append(nl);
		}
		for (final RuleEvaluation evaluation : indeterminate) {
			md.append("- ").append(DdlRiskReport.escape(evaluation.ruleId())).append(' ')
					.append(DdlRiskReport.escape(items.get(evaluation.changeId()).target().displayName()))
					.append(": ").append(DdlRiskReport.escape(evaluation.note())).append(nl);
		}
		md.append(nl).append("## Out of scope").append(nl).append(nl);
		final List<SchemaDriftItem> outOfScope = result.items().stream()
				.filter(item -> item.scope() == DiagnosticScope.OUT_OF_SCOPE).toList();
		if (outOfScope.isEmpty()) {
			md.append("None.").append(nl);
		}
		for (final SchemaDriftItem item : outOfScope) {
			md.append("- ").append(item.outOfScopeReason()).append(' ').append(item.kind()).append(' ')
					.append(DdlRiskReport.escape(item.target().displayName()));
			if (!item.differingProperties().isEmpty()) {
				md.append(" (").append(DdlRiskReport.escape(String.join(", ", item.differingProperties())))
						.append(')');
			}
			md.append(nl);
		}
		md.append(nl).append("## Not checked").append(nl).append(nl);
		md.append("- Expression comparison: ").append(result.coverage().expressionComparison()).append(nl);
		md.append("- Categories: ")
				.append(DdlRiskReport.escape(String.join(", ", result.coverage().uncheckedCategories()))).append(nl);
		for (final String note : result.coverage().inputNotes()) {
			md.append("- ").append(DdlRiskReport.escape(note)).append(nl);
		}
		if (!result.configurationDiagnostics().isEmpty()) {
			md.append(nl).append("## Configuration diagnostics").append(nl).append(nl);
			for (final ConfigurationDiagnostic diagnostic : result.configurationDiagnostics()) {
				md.append("- ").append(diagnostic.severity()).append(' ')
						.append(DdlRiskReport.escape(diagnostic.code())).append(": ")
						.append(DdlRiskReport.escape(diagnostic.message())).append(nl);
			}
		}
		return md.toString();
	}
}
