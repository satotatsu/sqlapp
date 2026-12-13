/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.DiagnosticSuppression;
import com.sqlapp.data.diagnostics.DiagnosticTarget;
import com.sqlapp.data.diagnostics.SeverityThreshold;
import com.sqlapp.data.schemas.ColumnRenameDetection;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads the YAML configuration of DDL risk diagnostics.
 *
 * <pre>
 * beforeSchemaFile: schema/before.xml
 * afterSchemaFile: schema/after.xml
 * reportFile: reports/ddl-risk.json
 * markdownReportFile: reports/ddl-risk.md
 * sarifReportFile: reports/ddl-risk.sarif
 * databaseProduct: PostgreSQL      # only when the Schema XML does not record it
 * databaseVersion: "16"
 * columnRenameDetection: NONE     # NONE (default), INFER or EXPLICIT, as used for generateDiffSql
 * columnRenamesFile: renames.yaml # column rename declarations, with EXPLICIT
 * policy:
 *   failOnSeverity: ERROR          # INFO, WARNING, ERROR or NONE
 *   failOnIndeterminate: false
 *   failOnLiveDataFailure: true    # with liveData: fail when existing rows break the change
 *   ruleSeverities:
 *     DDL003: ERROR
 *   suppressions:
 *     - id: remove-legacy-column
 *       ruleId: DDL002
 *       target: { catalog: app, schema: public, type: COLUMN, parent: customer, name: legacy_code }
 *       reason: Approved removal after the retention period
 * liveData:                        # opt-in; needs the command's dataSource
 *   enabled: true
 *   queryTimeoutSeconds: 60
 * </pre>
 *
 * Relative paths are resolved against the directory of the configuration file.
 * Unknown keys and values of the wrong type are errors; nothing is guessed. A
 * target part that is missing or {@code null} means "not set", never a
 * wildcard. A standalone policy file has the keys of {@code policy} at its
 * root.
 */
public final class DdlRiskConfigurationFile {
	private static final Set<String> ROOT_KEYS = Set.of("beforeSchemaFile", "afterSchemaFile", "reportFile",
			"markdownReportFile", "sarifReportFile", "databaseProduct", "databaseVersion", "columnRenameDetection",
			"columnRenamesFile", "policy", "sqlFiles", "inputNotes", "liveData");
	private static final Set<String> POLICY_KEYS = Set.of("failOnSeverity", "failOnIndeterminate", "ruleSeverities",
			"suppressions", "failOnLiveDataFailure");
	private static final Set<String> LIVE_DATA_KEYS = Set.of("enabled", "queryTimeoutSeconds");
	private static final Set<String> SUPPRESSION_KEYS = Set.of("id", "ruleId", "target", "reason");
	private static final Set<String> TARGET_KEYS = Set.of("catalog", "schema", "type", "parent", "name");

	private static final YAMLMapper MAPPER = YAMLMapper.builder().build();

	private DdlRiskConfigurationFile() {
	}

	/** Configuration read from a file. Paths are absolute or {@code null}. */
	public record Configuration(File beforeSchemaFile, File afterSchemaFile, File reportFile, File markdownReportFile,
			File sarifReportFile,
			String databaseProduct, String databaseVersion, ColumnRenameDetection columnRenameDetection,
			File columnRenamesFile, DiagnosticPolicy policy, boolean policySet, List<File> sqlFiles,
			List<String> inputNotes, LiveDataSettings liveData) {
		public Configuration {
			sqlFiles = List.copyOf(sqlFiles);
			inputNotes = List.copyOf(inputNotes);
		}
	}

	/**
	 * Policy with the keys that were set, so that conflicting settings can be
	 * detected.
	 */
	public record PolicySettings(DiagnosticPolicy policy, boolean failOnSeveritySet, boolean failOnIndeterminateSet,
			boolean failOnLiveDataFailureSet) {
	}

	/**
	 * The {@code liveData} settings.
	 *
	 * @param enabled             whether the checks run; required
	 * @param queryTimeoutSeconds query timeout per check, or {@code null}
	 */
	public record LiveDataSettings(boolean enabled, Integer queryTimeoutSeconds) {
	}

	/** Reads a configuration file. */
	public static Configuration read(final File file) {
		final JsonNode root = parse(file, "DDL risk configuration");
		final List<String> errors = new ArrayList<>();
		if (root == null || !root.isObject()) {
			throw new DiagnosticConfigurationException("DDL risk configuration must be a mapping: " + file);
		}
		unknownKeys(root, ROOT_KEYS, "", errors);
		final File base = file.getAbsoluteFile().getParentFile();
		final File before = path(root, "beforeSchemaFile", base, true, errors);
		final File after = path(root, "afterSchemaFile", base, true, errors);
		final File report = path(root, "reportFile", base, false, errors);
		final File markdown = path(root, "markdownReportFile", base, false, errors);
		final File sarif = path(root, "sarifReportFile", base, false, errors);
		final String product = scalar(root, "databaseProduct", "", errors);
		final String version = scalar(root, "databaseVersion", "", errors);
		ColumnRenameDetection renames = ColumnRenameDetection.NONE;
		final String renameText = scalar(root, "columnRenameDetection", "", errors);
		if (renameText != null) {
			try {
				renames = renameDetection(renameText);
			} catch (final DiagnosticConfigurationException e) {
				errors.add("columnRenameDetection: NONE, INFER or EXPLICIT is required: " + renameText);
			}
		}
		final File renamesFile = path(root, "columnRenamesFile", base, false, errors);
		PolicySettings policy = new PolicySettings(DiagnosticPolicy.DEFAULT, false, false, false);
		final JsonNode policyNode = root.get("policy");
		if (policyNode != null && !policyNode.isNull()) {
			policy = policy(policyNode, "policy", errors);
		}
		final List<File> sqlFiles = new ArrayList<>();
		for (final String value : texts(root, "sqlFiles", errors)) {
			sqlFiles.add(resolve(base, value));
		}
		final List<String> notes = texts(root, "inputNotes", errors);
		final LiveDataSettings liveData = liveData(root.get("liveData"), errors);
		fail(errors, file);
		return new Configuration(before, after, report, markdown, sarif, product, version, renames, renamesFile,
				policy.policy(), policyNode != null && !policyNode.isNull(), sqlFiles, notes, liveData);
	}

	private static LiveDataSettings liveData(final JsonNode node, final List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add("liveData: a mapping is required");
			return null;
		}
		unknownKeys(node, LIVE_DATA_KEYS, "liveData", errors);
		final JsonNode enabled = node.get("enabled");
		if (enabled == null || !enabled.isBoolean()) {
			errors.add("liveData.enabled: true or false is required" + (enabled == null ? "" : ": " + enabled));
			return null;
		}
		Integer timeout = null;
		final JsonNode timeoutNode = node.get("queryTimeoutSeconds");
		if (timeoutNode != null && !timeoutNode.isNull()) {
			if (timeoutNode.isIntegralNumber() && timeoutNode.asInt() > 0) {
				timeout = timeoutNode.asInt();
			} else {
				errors.add("liveData.queryTimeoutSeconds: a positive integer is required: " + timeoutNode);
			}
		}
		return new LiveDataSettings(enabled.asBoolean(), timeout);
	}

	/** Reads a standalone policy file whose root has the keys of {@code policy}. */
	public static PolicySettings readPolicy(final File file) {
		final JsonNode root = parse(file, "DDL risk policy");
		final List<String> errors = new ArrayList<>();
		final PolicySettings settings = policy(root, "", errors);
		fail(errors, file);
		return settings;
	}

	/** Parses a severity threshold: INFO, WARNING, ERROR or NONE. */
	public static SeverityThreshold threshold(final String value) {
		try {
			return SeverityThreshold.valueOf(value.strip().toUpperCase(Locale.ROOT));
		} catch (final IllegalArgumentException e) {
			throw new DiagnosticConfigurationException("failOnSeverity must be INFO, WARNING, ERROR or NONE: " + value);
		}
	}

	/** Parses NONE, INFER or EXPLICIT. */
	public static ColumnRenameDetection renameDetection(final String value) {
		try {
			return ColumnRenameDetection.valueOf(value.strip().toUpperCase(Locale.ROOT));
		} catch (final IllegalArgumentException e) {
			throw new DiagnosticConfigurationException(
					"columnRenameDetection must be NONE, INFER or EXPLICIT: " + value);
		}
	}

	static JsonNode parse(final File file, final String what) {
		final String text;
		try {
			text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
		} catch (final IOException e) {
			throw new DdlRiskFileException(what + " file cannot be read: " + file + ": " + e.getMessage(), e);
		}
		try {
			return MAPPER.readTree(text);
		} catch (final JacksonException e) {
			throw new DiagnosticConfigurationException(
					what + " file is not valid YAML: " + file + ": " + e.getOriginalMessage());
		}
	}

	private static void fail(final List<String> errors, final File file) {
		fail(errors, file, "DDL risk configuration");
	}

	static void fail(final List<String> errors, final File file, final String what) {
		if (!errors.isEmpty()) {
			throw new DiagnosticConfigurationException(what + " has errors: " + file
					+ System.lineSeparator() + "  " + String.join(System.lineSeparator() + "  ", errors));
		}
	}

	static PolicySettings policy(final JsonNode node, final String path, final List<String> errors) {
		if (node == null || !node.isObject()) {
			errors.add(label(path) + "a mapping is required");
			return new PolicySettings(DiagnosticPolicy.DEFAULT, false, false, false);
		}
		unknownKeys(node, POLICY_KEYS, path, errors);
		SeverityThreshold threshold = DiagnosticPolicy.DEFAULT.failOnSeverity();
		final String thresholdText = scalar(node, "failOnSeverity", path, errors);
		if (thresholdText != null) {
			try {
				threshold = threshold(thresholdText);
			} catch (final DiagnosticConfigurationException e) {
				errors.add(
						child(path, "failOnSeverity") + ": INFO, WARNING, ERROR or NONE is required: " + thresholdText);
			}
		}
		boolean failOnIndeterminate = false;
		final JsonNode indeterminate = node.get("failOnIndeterminate");
		if (indeterminate != null && !indeterminate.isNull()) {
			if (indeterminate.isBoolean()) {
				failOnIndeterminate = indeterminate.asBoolean();
			} else {
				errors.add(child(path, "failOnIndeterminate") + ": true or false is required: " + indeterminate);
			}
		}
		boolean failOnLiveDataFailure = DiagnosticPolicy.DEFAULT.failOnLiveDataFailure();
		final JsonNode liveFailure = node.get("failOnLiveDataFailure");
		if (liveFailure != null && !liveFailure.isNull()) {
			if (liveFailure.isBoolean()) {
				failOnLiveDataFailure = liveFailure.asBoolean();
			} else {
				errors.add(child(path, "failOnLiveDataFailure") + ": true or false is required: " + liveFailure);
			}
		}
		final Map<String, DiagnosticSeverity> severities = new LinkedHashMap<>();
		final JsonNode severityNode = node.get("ruleSeverities");
		if (severityNode != null && !severityNode.isNull()) {
			if (!severityNode.isObject()) {
				errors.add(child(path, "ruleSeverities") + ": a mapping of rule ID to severity is required");
			} else {
				for (final Iterator<String> names = severityNode.propertyNames().iterator(); names.hasNext();) {
					final String ruleId = names.next();
					final JsonNode value = severityNode.get(ruleId);
					try {
						severities.put(ruleId,
								DiagnosticSeverity.valueOf(value.asString().strip().toUpperCase(Locale.ROOT)));
					} catch (final RuntimeException e) {
						errors.add(child(path, "ruleSeverities." + ruleId) + ": INFO, WARNING or ERROR is required: "
								+ value);
					}
				}
			}
		}
		final List<DiagnosticSuppression> suppressions = new ArrayList<>();
		final JsonNode list = node.get("suppressions");
		if (list != null && !list.isNull()) {
			if (!list.isArray()) {
				errors.add(child(path, "suppressions") + ": a list is required");
			} else {
				for (int i = 0; i < list.size(); i++) {
					final DiagnosticSuppression suppression = suppression(list.get(i),
							child(path, "suppressions") + "[" + i + "]", errors);
					if (suppression != null) {
						suppressions.add(suppression);
					}
				}
			}
		}
		return new PolicySettings(
				new DiagnosticPolicy(threshold, failOnIndeterminate, severities, suppressions, failOnLiveDataFailure),
				thresholdText != null, indeterminate != null && !indeterminate.isNull(),
				liveFailure != null && !liveFailure.isNull());
	}

	private static DiagnosticSuppression suppression(final JsonNode node, final String path,
			final List<String> errors) {
		if (node == null || !node.isObject()) {
			errors.add(path + ": a mapping is required");
			return null;
		}
		final int before = errors.size();
		unknownKeys(node, SUPPRESSION_KEYS, path, errors);
		final String id = scalar(node, "id", path, errors);
		final String ruleId = scalar(node, "ruleId", path, errors);
		final JsonNode reasonNode = node.get("reason");
		final String reason = reasonNode == null || reasonNode.isNull() ? null : reasonNode.asString();
		if (id == null) {
			errors.add(path + ".id: required");
		}
		if (ruleId == null) {
			errors.add(path + ".ruleId: required");
		}
		if (reason == null || reason.isBlank()) {
			errors.add(path + ".reason: required; record why the risk is accepted");
		}
		final JsonNode targetNode = node.get("target");
		DiagnosticTarget target = null;
		if (targetNode == null || !targetNode.isObject()) {
			errors.add(path + ".target: a mapping with type and name is required");
		} else {
			unknownKeys(targetNode, TARGET_KEYS, path + ".target", errors);
			final String type = scalar(targetNode, "type", path + ".target", errors);
			if (type == null) {
				errors.add(path + ".target.type: required");
			} else {
				target = new DiagnosticTarget(raw(targetNode, "catalog"), raw(targetNode, "schema"), type,
						raw(targetNode, "parent"), raw(targetNode, "name"));
			}
		}
		if (errors.size() > before) {
			return null;
		}
		return new DiagnosticSuppression(id, ruleId, target, reason.strip());
	}

	/**
	 * Exact name: case and surrounding spaces are kept, because names are compared
	 * exactly.
	 */
	private static String raw(final JsonNode node, final String key) {
		final JsonNode value = node.get(key);
		return value == null || value.isNull() ? null : value.asString();
	}

	static String scalar(final JsonNode node, final String key, final String path, final List<String> errors) {
		final JsonNode value = node.get(key);
		if (value == null || value.isNull()) {
			return null;
		}
		if (!value.isValueNode() || value.asString().isBlank()) {
			errors.add(child(path, key) + ": a value is required: " + value);
			return null;
		}
		return value.asString().strip();
	}

	static List<String> texts(final JsonNode node, final String key, final List<String> errors) {
		final JsonNode value = node.get(key);
		final List<String> result = new ArrayList<>();
		if (value == null || value.isNull()) {
			return result;
		}
		if (!value.isArray()) {
			errors.add(key + ": a list is required");
			return result;
		}
		for (int i = 0; i < value.size(); i++) {
			final JsonNode item = value.get(i);
			if (!item.isValueNode() || item.asString().isBlank()) {
				errors.add(key + "[" + i + "]: a text is required");
			} else {
				result.add(item.asString().strip());
			}
		}
		return result;
	}

	static File path(final JsonNode node, final String key, final File base, final boolean required,
			final List<String> errors) {
		final String value = scalar(node, key, "", errors);
		if (value == null) {
			if (required) {
				errors.add(key + ": required");
			}
			return null;
		}
		return resolve(base, value);
	}

	private static File resolve(final File base, final String value) {
		final File file = new File(value);
		return file.isAbsolute() || base == null ? file.getAbsoluteFile() : new File(base, value).getAbsoluteFile();
	}

	static void unknownKeys(final JsonNode node, final Set<String> keys, final String path,
			final List<String> errors) {
		for (final Iterator<String> names = node.propertyNames().iterator(); names.hasNext();) {
			final String name = names.next();
			if (!keys.contains(name)) {
				errors.add(child(path, name) + ": unknown key");
			}
		}
	}

	private static String child(final String path, final String key) {
		return path.isEmpty() ? key : path + "." + key;
	}

	private static String label(final String path) {
		return path.isEmpty() ? "" : path + ": ";
	}
}
