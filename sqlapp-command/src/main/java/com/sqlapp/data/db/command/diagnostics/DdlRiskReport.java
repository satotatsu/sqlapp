/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import com.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.DiagnosticRule;
import com.sqlapp.data.diagnostics.DiagnosticScope;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.DiagnosticSuppression;
import com.sqlapp.data.diagnostics.DiagnosticTarget;
import com.sqlapp.data.diagnostics.ExecutionStatus;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.diagnostics.FingerprintBuilder;
import com.sqlapp.data.diagnostics.LiveDataCheck;
import com.sqlapp.data.diagnostics.RuleEvaluation;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.diagnostics.DdlRiskLiveData;
import com.sqlapp.data.schemas.diagnostics.DdlRiskResult;
import com.sqlapp.data.schemas.diagnostics.DdlRiskRules;
import com.sqlapp.data.schemas.diagnostics.DdlRiskSummary;
import com.sqlapp.data.schemas.diagnostics.OutOfScopeReason;
import com.sqlapp.data.schemas.diagnostics.SchemaChange;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON, Markdown and console forms of a DDL risk result.
 * <p>
 * The JSON report has a fixed key order. Its {@code reportFingerprint} covers
 * every other field, encoded with the typed {@link FingerprintBuilder} encoding
 * by walking the report in that order; maps keep their order and numbers are
 * integers. Formatting changes of the JSON text do not change the fingerprint.
 * {@code inputs} hold the SHA-256 of the exact input bytes, and
 * {@code configurationFingerprint} is stable across runs with the same
 * settings, whereas the report fingerprint includes {@code generatedAt}.
 * </p>
 */
public final class DdlRiskReport {
	/** Artifact type of the JSON report. */
	public static final String ARTIFACT_TYPE = "sqlapp.ddl-risk-report";
	/** Current JSON format version. */
	public static final int FORMAT_VERSION = 1;
	/** Statement printed in every form of the report. */
	public static final String NOTICE = "This report is not a safety guarantee. It lists what the rules checked, "
			+ "what they could not decide and what was out of scope; live data was not checked.";

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	private DdlRiskReport() {
	}

	/** Files and digests of the inputs of a run. Any value can be {@code null}. */
	public record Inputs(File beforeSchemaFile, String beforeSha256, File afterSchemaFile, String afterSha256,
			File configurationFile, String configurationSha256, File policyFile, String policySha256,
			File columnRenamesFile, String columnRenamesSha256) {
		public static final Inputs NONE = new Inputs(null, null, null, null, null, null, null, null, null, null);
	}

	// ------------------------------------------------------------------ JSON

	public static String toJson(final DdlRiskResult result, final Inputs inputs, final Instant generatedAt) {
		return write(toMap(result, inputs, generatedAt));
	}

	/** Report of a run that failed before the diagnostics completed. */
	public static String failureJson(final FailureKind kind, final String stage, final String message,
			final Inputs inputs, final Instant generatedAt) {
		final Map<String, Object> map = envelope(inputs, generatedAt);
		map.put("execution", execution(ExecutionStatus.FAILED, kind, stage, message));
		map.put("policyPassed", null);
		return write(withFingerprint(map));
	}

	public static Map<String, Object> toMap(final DdlRiskResult result, final Inputs inputs,
			final Instant generatedAt) {
		final Map<String, Object> map = envelope(inputs, generatedAt);
		map.put("execution", execution(ExecutionStatus.COMPLETED,
				result.policyPassed() ? null : FailureKind.POLICY_FAILED, null, null));
		map.put("policyPassed", result.policyPassed());
		map.put("policyReasons", result.policyResult().reasons());
		map.put("configurationFingerprint", configurationFingerprint(result, inputs));
		map.put("ruleset", ruleset(result));
		final Map<String, Object> database = new LinkedHashMap<>();
		database.put("product", result.database().product());
		database.put("beforeVersion", result.database().beforeVersion());
		database.put("afterVersion", result.database().afterVersion());
		database.put("source", result.database().source());
		map.put("database", database);
		map.put("policy", policy(result.policy()));
		final Map<String, Object> coverage = new LinkedHashMap<>();
		coverage.put("handwrittenSql", result.coverage().handwrittenSqlStatus());
		coverage.put("sqlFilesNotAnalyzed", result.coverage().sqlFilesNotAnalyzed());
		coverage.put("uncheckedCategories", result.coverage().uncheckedCategories());
		coverage.put("liveDataVerification", result.coverage().liveDataVerification().name());
		coverage.put("inputNotes", result.coverage().inputNotes());
		coverage.put("columnRenameDetection", result.coverage().columnRenameDetection().name());
		map.put("coverage", coverage);
		map.put("summary", summary(result.summary()));
		final List<Object> changes = new ArrayList<>();
		for (final SchemaChange change : result.changes()) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("changeId", change.changeId());
			item.put("kind", change.kind().name());
			item.put("target", target(change.target()));
			item.put("previousTarget", change.previousTarget() == null ? null : target(change.previousTarget()));
			item.put("renameSource", change.renameSource() == null ? null : change.renameSource().name());
			item.put("scope", change.scope().name());
			item.put("outOfScopeReason", change.outOfScopeReason() == null ? null : change.outOfScopeReason().name());
			item.put("changedProperties", change.changedProperties());
			item.put("before", change.before());
			item.put("after", change.after());
			item.put("note", change.note());
			changes.add(item);
		}
		map.put("changes", changes);
		final List<Object> evaluations = new ArrayList<>();
		for (final RuleEvaluation evaluation : result.evaluations()) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("ruleId", evaluation.ruleId());
			item.put("ruleVersion", evaluation.ruleVersion());
			item.put("changeId", evaluation.changeId());
			item.put("outcome", evaluation.outcome().name());
			item.put("evidence", evaluation.evidence().name());
			item.put("findingIds", evaluation.findingIds());
			item.put("note", evaluation.note());
			evaluations.add(item);
		}
		map.put("evaluations", evaluations);
		final List<Object> findings = new ArrayList<>();
		final Set<String> suggestedIds = new HashSet<>();
		result.policy().suppressions().forEach(suppression -> suggestedIds.add(suppression.id()));
		for (final DiagnosticFinding finding : result.findings()) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("findingId", finding.id());
			item.put("ruleId", finding.ruleId());
			item.put("changeId", finding.changeId());
			item.put("target", target(finding.target()));
			item.put("defaultSeverity", finding.defaultSeverity().name());
			item.put("effectiveSeverity", finding.effectiveSeverity().name());
			item.put("evidence", finding.evidence().name());
			item.put("reason", finding.reason());
			item.put("action", finding.action());
			item.put("reference", finding.reference());
			item.put("requiresLiveData", finding.requiresLiveData());
			item.put("liveDataChecks", finding.liveDataChecks());
			item.put("liveDataVerification", finding.liveDataVerification().name());
			item.put("suppressed", finding.isSuppressed());
			item.put("suppressionId", finding.isSuppressed() ? finding.suppression().id() : null);
			item.put("suppressionReason", finding.isSuppressed() ? finding.suppression().reason() : null);
			item.put("suppressionSnippet", finding.isSuppressed() ? null : suppressionYaml(finding, suggestedIds));
			findings.add(item);
		}
		map.put("findings", findings);
		final List<Object> diagnostics = new ArrayList<>();
		for (final ConfigurationDiagnostic diagnostic : result.configurationDiagnostics()) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("code", diagnostic.code());
			item.put("severity", diagnostic.severity().name());
			item.put("message", diagnostic.message());
			item.put("suppressionId", diagnostic.suppressionId());
			diagnostics.add(item);
		}
		map.put("configurationDiagnostics", diagnostics);
		map.put("liveData", liveData(result));
		return withFingerprint(map);
	}

	private static Map<String, Object> liveData(final DdlRiskResult result) {
		final DdlRiskLiveData liveData = result.liveData();
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("performed", liveData.performed());
		map.put("failOnLiveDataFailure", result.policy().failOnLiveDataFailure());
		final DdlRiskLiveData.Conditions conditions = liveData.conditions();
		if (conditions == null) {
			map.put("conditions", null);
		} else {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("productName", conditions.productName());
			item.put("productVersion", conditions.productVersion());
			item.put("checkedAt", conditions.checkedAt());
			item.put("isolationLevel", conditions.isolationLevel());
			item.put("readOnlyAccepted", conditions.readOnlyAccepted());
			item.put("warnings", conditions.warnings());
			map.put("conditions", item);
		}
		final List<Object> checks = new ArrayList<>();
		for (final LiveDataCheck check : liveData.checks()) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("findingId", check.findingId());
			item.put("ruleId", check.ruleId());
			item.put("changeId", check.changeId());
			item.put("kind", check.kind());
			item.put("evidence", check.evidence().name());
			item.put("status", check.status().name());
			item.put("counts", new LinkedHashMap<>(check.counts()));
			item.put("sql", check.sql());
			item.put("reason", check.reason());
			checks.add(item);
		}
		map.put("checks", checks);
		return map;
	}

	private static Map<String, Object> envelope(final Inputs inputs, final Instant generatedAt) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("artifactType", ARTIFACT_TYPE);
		map.put("formatVersion", FORMAT_VERSION);
		map.put("generatedAt", generatedAt.toString());
		map.put("producerVersion", producerVersion());
		map.put("notice", NOTICE);
		final Map<String, Object> files = new LinkedHashMap<>();
		files.put("beforeSchemaFile", file(inputs.beforeSchemaFile(), inputs.beforeSha256()));
		files.put("afterSchemaFile", file(inputs.afterSchemaFile(), inputs.afterSha256()));
		files.put("configurationFile", file(inputs.configurationFile(), inputs.configurationSha256()));
		files.put("policyFile", file(inputs.policyFile(), inputs.policySha256()));
		files.put("columnRenamesFile", file(inputs.columnRenamesFile(), inputs.columnRenamesSha256()));
		map.put("inputs", files);
		return map;
	}

	private static Map<String, Object> file(final File file, final String sha256) {
		if (file == null) {
			return null;
		}
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("path", file.getPath());
		map.put("sha256", sha256);
		return map;
	}

	private static Map<String, Object> execution(final ExecutionStatus status, final FailureKind kind,
			final String stage, final String message) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("status", status.name());
		map.put("failureKind", kind == null ? null : kind.name());
		map.put("stage", stage);
		map.put("message", message);
		return map;
	}

	private static Map<String, Object> ruleset(final DdlRiskResult result) {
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
			item.put("requiresLiveData", rule.requiresLiveData());
			item.put("liveDataChecks", rule.liveDataChecks());
			rules.add(item);
		}
		map.put("rules", rules);
		return map;
	}

	private static Map<String, Object> policy(final DiagnosticPolicy policy) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("failOnSeverity", policy.failOnSeverity().name());
		map.put("failOnIndeterminate", policy.failOnIndeterminate());
		final Map<String, Object> severities = new LinkedHashMap<>();
		new TreeMap<>(policy.ruleSeverities()).forEach((key, value) -> severities.put(key, value.name()));
		map.put("ruleSeverities", severities);
		final List<Object> suppressions = new ArrayList<>();
		for (final DiagnosticSuppression suppression : policy.suppressions()) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", suppression.id());
			item.put("ruleId", suppression.ruleId());
			item.put("target", target(suppression.target()));
			item.put("reason", suppression.reason());
			suppressions.add(item);
		}
		map.put("suppressions", suppressions);
		return map;
	}

	private static Map<String, Object> summary(final DdlRiskSummary summary) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("changes", summary.changes());
		map.put("inScopeChanges", summary.inScopeChanges());
		map.put("outOfScopeChanges", summary.outOfScopeChanges());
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
		map.put("sqlFilesNotAnalyzed", summary.sqlFilesNotAnalyzed());
		final Map<String, Object> live = new LinkedHashMap<>();
		for (final VerificationStatus status : VerificationStatus.values()) {
			live.put(status.name(), summary.findingsByLiveDataVerification().getOrDefault(status, 0));
		}
		map.put("findingsByLiveDataVerification", live);
		return map;
	}

	private static Map<String, Object> target(final DiagnosticTarget target) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("catalog", target.catalog());
		map.put("schema", target.schema());
		map.put("type", target.type());
		map.put("parent", target.parent());
		map.put("name", target.name());
		return map;
	}

	private static String configurationFingerprint(final DdlRiskResult result, final Inputs inputs) {
		final FingerprintBuilder builder = new FingerprintBuilder();
		builder.add(DdlRiskRules.RULESET_ID).add((long) result.rulesetVersion());
		builder.add(result.database().product()).add(result.database().beforeVersion())
				.add(result.database().afterVersion());
		fingerprint(builder, policy(result.policy()));
		fingerprint(builder, result.coverage().sqlFilesNotAnalyzed());
		fingerprint(builder, result.coverage().inputNotes());
		builder.add(result.coverage().columnRenameDetection().name());
		if (inputs.columnRenamesSha256() != null) {
			// Only with a declaration file, so that earlier fingerprints stay the same.
			builder.add(inputs.columnRenamesSha256());
		}
		if (result.liveData().performed() || !result.policy().failOnLiveDataFailure()) {
			// Only when live data is involved, so that earlier fingerprints stay the same.
			builder.add("liveData").add(result.liveData().performed()).add(result.policy().failOnLiveDataFailure());
		}
		return builder.sha256();
	}

	private static Map<String, Object> withFingerprint(final Map<String, Object> map) {
		map.remove("reportFingerprint");
		map.put("reportFingerprint", fingerprint(map));
		return map;
	}

	/**
	 * Fingerprint of a report map, ignoring its {@code reportFingerprint} field.
	 */
	static String fingerprint(final Map<String, Object> map) {
		final Map<String, Object> copy = new LinkedHashMap<>(map);
		copy.remove("reportFingerprint");
		final FingerprintBuilder builder = new FingerprintBuilder();
		fingerprint(builder, copy);
		return builder.sha256();
	}

	private static void fingerprint(final FingerprintBuilder builder, final Object value) {
		if (value == null) {
			builder.addNull();
		} else if (value instanceof Map<?, ?> map) {
			builder.startMap(map.size());
			for (final Map.Entry<?, ?> entry : map.entrySet()) {
				builder.add(String.valueOf(entry.getKey()));
				fingerprint(builder, entry.getValue());
			}
		} else if (value instanceof List<?> list) {
			builder.startList(list.size());
			list.forEach(item -> fingerprint(builder, item));
		} else if (value instanceof Boolean bool) {
			builder.add(bool);
		} else if (value instanceof Number number) {
			if (!(number instanceof Integer || number instanceof Long || number instanceof Short)) {
				throw new IllegalArgumentException("Only integer numbers are fingerprinted: " + number);
			}
			builder.add(number.longValue());
		} else {
			builder.add(value.toString());
		}
	}

	private static String write(final Map<String, Object> map) {
		return MAPPER.writeValueAsString(map) + System.lineSeparator();
	}

	/**
	 * Reads a JSON report and verifies its type, format version and fingerprint.
	 *
	 * @return the report as maps and lists in file order
	 * @throws IllegalArgumentException when the report is invalid or was changed
	 */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> read(final String json) {
		final Map<String, Object> map;
		try {
			map = MAPPER.readValue(json, LinkedHashMap.class);
		} catch (final JacksonException e) {
			throw new IllegalArgumentException("DDL risk report is not valid JSON: " + e.getOriginalMessage(), e);
		}
		if (!ARTIFACT_TYPE.equals(map.get("artifactType"))) {
			throw new IllegalArgumentException("Not a DDL risk report: artifactType " + map.get("artifactType"));
		}
		if (!Integer.valueOf(FORMAT_VERSION).equals(map.get("formatVersion"))) {
			throw new IllegalArgumentException("Unsupported DDL risk report formatVersion " + map.get("formatVersion")
					+ "; supported: " + FORMAT_VERSION);
		}
		final Object stored = map.get("reportFingerprint");
		if (!(stored instanceof String) || !stored.equals(fingerprint(map))) {
			throw new IllegalArgumentException("DDL risk report fingerprint mismatch: the report was changed");
		}
		return map;
	}

	private static String producerVersion() {
		final String version = DdlRiskReport.class.getPackage() == null ? null
				: DdlRiskReport.class.getPackage().getImplementationVersion();
		return version == null ? "unknown" : version;
	}

	// ------------------------------------------------------------------
	// suppression

	/**
	 * A suppression entry for a finding, to paste under
	 * {@code policy.suppressions}. The reason is left empty on purpose: an empty
	 * reason is a configuration error until the user records why the risk is
	 * accepted.
	 */
	static String suppressionYaml(final DiagnosticFinding finding, final Set<String> usedIds) {
		final DiagnosticTarget target = finding.target();
		final String base = (finding.ruleId() + "-" + (target.parent() == null ? "" : target.parent() + "-")
				+ (target.name() == null ? target.type() : target.name())).toLowerCase(Locale.ROOT)
				.replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
		String id = base.isEmpty() ? finding.ruleId().toLowerCase(Locale.ROOT) : base;
		for (int i = 2; usedIds.contains(id); i++) {
			id = base + "-" + i;
		}
		usedIds.add(id);
		final String nl = "\n";
		return "- id: " + quote(id) + nl + "  ruleId: " + quote(finding.ruleId()) + nl + "  target:" + nl
				+ "    catalog: " + quote(target.catalog()) + nl + "    schema: " + quote(target.schema()) + nl
				+ "    type: " + quote(target.type()) + nl + "    parent: " + quote(target.parent()) + nl + "    name: "
				+ quote(target.name()) + nl + "  reason: \"\"  # required: record why the risk is accepted" + nl;
	}

	/** YAML double-quoted scalar, or {@code null}. */
	static String quote(final String value) {
		if (value == null) {
			return "null";
		}
		final StringBuilder builder = new StringBuilder("\"");
		for (int i = 0; i < value.length(); i++) {
			final char c = value.charAt(i);
			switch (c) {
			case '"' -> builder.append("\\\"");
			case '\\' -> builder.append("\\\\");
			case '\n' -> builder.append("\\n");
			case '\r' -> builder.append("\\r");
			case '\t' -> builder.append("\\t");
			default -> {
				if (c < 0x20) {
					builder.append(String.format(Locale.ROOT, "\\x%02x", (int) c));
				} else {
					builder.append(c);
				}
			}
			}
		}
		return builder.append('"').toString();
	}

	// ------------------------------------------------------------------ text

	/** Short console summary. */
	public static String toText(final DdlRiskResult result) {
		final DdlRiskSummary summary = result.summary();
		final String nl = System.lineSeparator();
		final StringBuilder builder = new StringBuilder();
		builder.append("DDL risk diagnostics (").append(result.rulesetId()).append(" v").append(result.rulesetVersion())
				.append(", ").append(result.database().product()).append(")").append(nl);
		builder.append("  policy: ").append(result.policyPassed() ? "PASSED" : "FAILED");
		if (!result.policyPassed()) {
			builder.append(" - ").append(String.join("; ", result.policyResult().reasons()));
		}
		builder.append(nl);
		builder.append("  changes: ").append(summary.changes()).append(" (in scope ").append(summary.inScopeChanges())
				.append(", out of scope ").append(summary.outOfScopeChanges()).append(')').append(nl);
		builder.append("  rule evaluations: ").append(summary.ruleEvaluations()).append(" (risk ")
				.append(summary.outcomes().get(RuleOutcome.RISK_DETECTED)).append(", no risk detected ")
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
		builder.append("  hand-written SQL: ").append(result.coverage().handwrittenSqlStatus()).append(nl);
		builder.append("  live data: ");
		if (result.liveData().performed()) {
			final Map<VerificationStatus, Integer> live = summary.findingsByLiveDataVerification();
			builder.append(result.coverage().liveDataVerification()).append(" (failed ")
					.append(live.get(VerificationStatus.FAILED)).append(", indeterminate ")
					.append(live.get(VerificationStatus.INDETERMINATE)).append(", passed ")
					.append(live.get(VerificationStatus.PASSED)).append(", not performed ")
					.append(live.get(VerificationStatus.NOT_PERFORMED)).append(')');
		} else {
			builder.append("NOT_PERFORMED (no connection)");
		}
		builder.append(nl);
		for (final DiagnosticFinding finding : result.findings()) {
			builder.append("  ").append(finding.isSuppressed() ? "suppressed " : "").append(finding.effectiveSeverity())
					.append(' ').append(finding.ruleId()).append(' ').append(finding.target().displayName())
					.append(": ").append(finding.reason());
			if (finding.liveDataVerification() != VerificationStatus.NOT_PERFORMED) {
				builder.append(" [live data ").append(finding.liveDataVerification()).append(']');
			}
			builder.append(nl);
		}
		builder.append("  ").append(NOTICE).append(nl);
		return builder.toString();
	}

	/** Markdown report for review. */
	public static String toMarkdown(final DdlRiskResult result) {
		final DdlRiskSummary summary = result.summary();
		final String nl = "\n";
		final StringBuilder md = new StringBuilder();
		md.append("# DDL risk diagnostics").append(nl).append(nl);
		md.append("> ").append(NOTICE).append(nl).append(nl);
		md.append("- Policy: **").append(result.policyPassed() ? "PASSED" : "FAILED").append("**");
		if (!result.policyPassed()) {
			md.append(" — ").append(escape(String.join("; ", result.policyResult().reasons())));
		}
		md.append(nl);
		md.append("- Database: ").append(escape(result.database().product())).append(' ')
				.append(escape(String.valueOf(result.database().beforeVersion()))).append(" → ")
				.append(escape(String.valueOf(result.database().afterVersion()))).append(nl);
		md.append("- Ruleset: ").append(escape(result.rulesetId())).append(" v").append(result.rulesetVersion())
				.append(nl);
		md.append("- Policy settings: failOnSeverity ").append(result.policy().failOnSeverity())
				.append(", failOnIndeterminate ").append(result.policy().failOnIndeterminate())
				.append(", failOnLiveDataFailure ").append(result.policy().failOnLiveDataFailure()).append(nl);
		if (result.policy().failOnIndeterminate()) {
			md.append("- failOnIndeterminate does not cover out-of-scope changes or hand-written SQL.").append(nl);
		}
		md.append(nl).append("## Summary").append(nl).append(nl);
		md.append("| Item | Count |").append(nl).append("|---|---:|").append(nl);
		row(md, "Changes", summary.changes());
		row(md, "In scope", summary.inScopeChanges());
		row(md, "Out of scope", summary.outOfScopeChanges());
		for (final OutOfScopeReason reason : OutOfScopeReason.values()) {
			row(md, "Out of scope: " + reason, summary.outOfScopeByReason().getOrDefault(reason, 0));
		}
		row(md, "Rule evaluations", summary.ruleEvaluations());
		for (final RuleOutcome outcome : RuleOutcome.values()) {
			row(md, "Outcome: " + outcome, summary.outcomes().getOrDefault(outcome, 0));
		}
		row(md, "Findings", summary.findings());
		for (final DiagnosticSeverity severity : DiagnosticSeverity.values()) {
			row(md, "Unsuppressed " + severity, summary.unsuppressedFindingsBySeverity().getOrDefault(severity, 0));
		}
		row(md, "Suppressed findings", summary.suppressedFindings());
		row(md, "Unused suppressions", summary.unusedSuppressions());
		row(md, "Hand-written SQL files not analyzed", summary.sqlFilesNotAnalyzed());
		for (final VerificationStatus status : VerificationStatus.values()) {
			row(md, "Live data " + status, summary.findingsByLiveDataVerification().getOrDefault(status, 0));
		}
		md.append(nl).append("## Findings").append(nl).append(nl);
		if (result.findings().isEmpty()) {
			md.append("No risk was detected by the recorded rules.").append(nl);
		}
		final Set<String> usedIds = new HashSet<>();
		result.policy().suppressions().forEach(suppression -> usedIds.add(suppression.id()));
		for (final DiagnosticFinding finding : result.findings()) {
			md.append("### ").append(escape(finding.id())).append(' ').append(escape(finding.ruleId())).append(' ')
					.append(finding.effectiveSeverity());
			if (finding.effectiveSeverity() != finding.defaultSeverity()) {
				md.append(" (default ").append(finding.defaultSeverity()).append(')');
			}
			md.append(nl).append(nl);
			md.append("- Target: ").append(escape(finding.target().displayName())).append(nl);
			md.append("- Change: ").append(escape(String.valueOf(finding.changeId()))).append(nl);
			md.append("- Reason: ").append(escape(finding.reason())).append(nl);
			md.append("- Action: ").append(escape(finding.action())).append(nl);
			md.append("- Live data verification: ").append(finding.liveDataVerification()).append(nl);
			for (final LiveDataCheck check : result.liveData().checks()) {
				if (check.findingId().equals(finding.id())) {
					md.append("  - ").append(escape(check.kind())).append(' ').append(check.status());
					if (!check.counts().isEmpty()) {
						md.append(" (").append(escape(check.counts().toString())).append(')');
					}
					md.append(": ").append(escape(check.reason())).append(nl);
				}
			}
			if (finding.isSuppressed()) {
				md.append("- Suppressed by ").append(escape(finding.suppression().id())).append(": ")
						.append(escape(finding.suppression().reason())).append(nl);
				if (finding.liveDataVerification() == VerificationStatus.FAILED) {
					md.append("- **The live-data check failed for this suppressed finding: the change fails on the "
							+ "current data. Review the suppression.**").append(nl);
				}
			} else {
				md.append(nl).append("To accept this risk, add under `policy.suppressions` and fill in the reason:")
						.append(nl).append(nl);
				fence(md, "yaml", suppressionYaml(finding, usedIds));
			}
			md.append(nl);
		}
		final List<RuleEvaluation> indeterminate = result.evaluations().stream()
				.filter(evaluation -> evaluation.outcome() == RuleOutcome.INDETERMINATE).toList();
		md.append("## Indeterminate").append(nl).append(nl);
		if (indeterminate.isEmpty()) {
			md.append("None.").append(nl);
		}
		final Map<String, SchemaChange> changes = new LinkedHashMap<>();
		result.changes().forEach(change -> changes.put(change.changeId(), change));
		for (final RuleEvaluation evaluation : indeterminate) {
			md.append("- ").append(escape(evaluation.ruleId())).append(' ')
					.append(escape(changes.get(evaluation.changeId()).target().displayName())).append(": ")
					.append(escape(evaluation.note())).append(nl);
		}
		md.append(nl).append("## Out of scope").append(nl).append(nl);
		final List<SchemaChange> outOfScope = result.changes().stream()
				.filter(change -> change.scope() == DiagnosticScope.OUT_OF_SCOPE).toList();
		if (outOfScope.isEmpty()) {
			md.append("None.").append(nl);
		}
		for (final SchemaChange change : outOfScope) {
			md.append("- ").append(change.outOfScopeReason()).append(' ').append(change.kind()).append(' ')
					.append(escape(change.target().displayName()));
			if (change.previousTarget() != null) {
				md.append(" from ").append(escape(change.previousTarget().name()));
				if (change.renameSource() != null) {
					md.append(" (").append(change.renameSource()).append(" rename)");
				}
			}
			if (!change.changedProperties().isEmpty()) {
				md.append(" (").append(escape(String.join(", ", change.changedProperties()))).append(')');
			}
			md.append(nl);
		}
		md.append(nl).append("## Live-data checks").append(nl).append(nl);
		final DdlRiskLiveData.Conditions conditions = result.liveData().conditions();
		if (conditions == null) {
			md.append("Not performed: no connection was given. Data-dependent findings are static only.").append(nl);
		} else {
			md.append("- Connected: ").append(escape(conditions.productName())).append(' ')
					.append(escape(conditions.productVersion())).append(nl);
			md.append("- Checked at: ").append(escape(conditions.checkedAt())).append(" (a snapshot; later writes "
					+ "are not covered)").append(nl);
			md.append("- Isolation: ").append(escape(conditions.isolationLevel())).append(", read-only accepted: ")
					.append(conditions.readOnlyAccepted()).append(nl);
			for (final String warning : conditions.warnings()) {
				md.append("- Warning: ").append(escape(warning)).append(nl);
			}
			md.append("- Only counts are recorded; no row values are stored.").append(nl);
		}
		md.append(nl).append("## Not checked").append(nl).append(nl);
		md.append("- Column rename detection: ").append(result.coverage().columnRenameDetection()).append(nl);
		md.append("- Hand-written SQL: ").append(result.coverage().handwrittenSqlStatus());
		if (!result.coverage().sqlFilesNotAnalyzed().isEmpty()) {
			md.append(" (").append(escape(String.join(", ", result.coverage().sqlFilesNotAnalyzed()))).append(')');
		}
		md.append(nl);
		md.append("- Categories: ").append(escape(String.join(", ", result.coverage().uncheckedCategories())))
				.append(nl);
		for (final String note : result.coverage().inputNotes()) {
			md.append("- ").append(escape(note)).append(nl);
		}
		if (!result.configurationDiagnostics().isEmpty()) {
			md.append(nl).append("## Configuration diagnostics").append(nl).append(nl);
			for (final ConfigurationDiagnostic diagnostic : result.configurationDiagnostics()) {
				md.append("- ").append(diagnostic.severity()).append(' ').append(escape(diagnostic.code())).append(": ")
						.append(escape(diagnostic.message())).append(nl);
			}
		}
		return md.toString();
	}

	private static void row(final StringBuilder md, final String label, final int count) {
		md.append("| ").append(label).append(" | ").append(count).append(" |\n");
	}

	private static void fence(final StringBuilder md, final String language, final String text) {
		int longest = 0;
		int run = 0;
		for (int i = 0; i < text.length(); i++) {
			run = text.charAt(i) == '`' ? run + 1 : 0;
			longest = Math.max(longest, run);
		}
		final String fence = "`".repeat(Math.max(3, longest + 1));
		md.append(fence).append(language).append('\n').append(text);
		if (!text.endsWith("\n")) {
			md.append('\n');
		}
		md.append(fence).append('\n');
	}

	/**
	 * Escapes Markdown syntax and HTML in text taken from identifiers or messages.
	 */
	static String escape(final String text) {
		if (text == null) {
			return "";
		}
		final StringBuilder builder = new StringBuilder(text.length());
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			switch (c) {
			case '\\', '`', '*', '_', '[', ']', '#', '|', '!', '~' -> builder.append('\\').append(c);
			case '<' -> builder.append("&lt;");
			case '>' -> builder.append("&gt;");
			case '&' -> builder.append("&amp;");
			case '\r', '\n' -> builder.append(' ');
			default -> builder.append(c);
			}
		}
		return builder.toString();
	}
}
