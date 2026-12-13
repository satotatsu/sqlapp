/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import com.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.DiagnosticRule;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.DiagnosticTarget;
import com.sqlapp.data.diagnostics.FingerprintBuilder;
import com.sqlapp.data.diagnostics.RuleEvaluation;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.schemas.diagnostics.DdlRiskResult;
import com.sqlapp.data.schemas.diagnostics.SchemaChange;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftItem;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftResult;

/**
 * SARIF 2.1.0 form of a diagnostics result, for CI systems such as GitHub code
 * scanning. See {@code docs/development/sarif-report-design.md}.
 * <p>
 * The SARIF report is a view of the result; the JSON report remains the review
 * evidence with its fingerprints. Each result points to the line of its target
 * in the Schema XML that a reviewer edits.
 * </p>
 */
public final class SarifReport {
	/** SARIF version written. */
	public static final String VERSION = "2.1.0";
	/** JSON schema of the SARIF version written. */
	public static final String SCHEMA = "https://json.schemastore.org/sarif-2.1.0.json";
	/** Name of the base URI that relative artifact paths use. */
	public static final String BASE_ID = "SRCROOT";
	/** Key of the partial fingerprint of a result. */
	public static final String FINGERPRINT_KEY = "sqlappTarget/v1";

	private SarifReport() {
	}

	/**
	 * @param result        DDL risk result
	 * @param afterSchema   Schema XML after the change, which results point to
	 * @param baseDirectory directory that artifact paths are relative to
	 */
	public static String toSarif(final DdlRiskResult result, final File afterSchema, final File baseDirectory) {
		final Map<String, DiagnosticTarget> targets = new LinkedHashMap<>();
		for (final SchemaChange change : result.changes()) {
			targets.put(change.changeId(), change.target());
		}
		final Map<String, Object> summary = new LinkedHashMap<>();
		summary.put("changes", result.summary().changes());
		summary.put("outOfScopeChanges", result.summary().outOfScopeChanges());
		summary.put("findings", result.summary().findings());
		summary.put("suppressedFindings", result.summary().suppressedFindings());
		summary.put("indeterminate", count(result.evaluations(), RuleOutcome.INDETERMINATE));
		return DdlRiskReport.write(run("sqlapp/ddl-risk/", result.rulesetId(), result.rulesetVersion(),
				result.rules(), result.evaluations(), result.findings(), targets, result.policy(),
				result.policyResult(), result.configurationDiagnostics(), summary, afterSchema, baseDirectory));
	}

	/**
	 * @param result         schema drift result
	 * @param expectedSchema expected Schema XML, which results point to
	 * @param baseDirectory  directory that artifact paths are relative to
	 */
	public static String toSarif(final SchemaDriftResult result, final File expectedSchema,
			final File baseDirectory) {
		final Map<String, DiagnosticTarget> targets = new LinkedHashMap<>();
		for (final SchemaDriftItem item : result.items()) {
			targets.put(item.itemId(), item.target());
		}
		final Map<String, Object> summary = new LinkedHashMap<>();
		summary.put("items", result.summary().items());
		summary.put("outOfScopeItems", result.summary().outOfScopeItems());
		summary.put("findings", result.summary().findings());
		summary.put("suppressedFindings", result.summary().suppressedFindings());
		summary.put("indeterminate", count(result.evaluations(), RuleOutcome.INDETERMINATE));
		return DdlRiskReport.write(run("sqlapp/schema-drift/", result.rulesetId(), result.rulesetVersion(),
				result.rules(), result.evaluations(), result.findings(), targets, result.policy(),
				result.policyResult(), result.configurationDiagnostics(), summary, expectedSchema, baseDirectory));
	}

	private static int count(final List<RuleEvaluation> evaluations, final RuleOutcome outcome) {
		return (int) evaluations.stream().filter(evaluation -> evaluation.outcome() == outcome).count();
	}

	private static Map<String, Object> run(final String category, final String rulesetId, final int rulesetVersion,
			final List<DiagnosticRule> rules, final List<RuleEvaluation> evaluations,
			final List<DiagnosticFinding> findings, final Map<String, DiagnosticTarget> targets,
			final DiagnosticPolicy policy, final DiagnosticPolicy.PolicyEvaluation policyResult,
			final List<ConfigurationDiagnostic> configurationDiagnostics, final Map<String, Object> summary,
			final File schemaFile, final File baseDirectory) {
		final Map<String, Integer> ruleIndexes = new LinkedHashMap<>();
		final List<Object> ruleList = new ArrayList<>();
		for (final DiagnosticRule rule : rules) {
			ruleIndexes.put(rule.id(), ruleList.size());
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("id", rule.id());
			item.put("shortDescription", Map.of("text", rule.title()));
			item.put("defaultConfiguration", Map.of("level", level(rule.defaultSeverity())));
			final Map<String, Object> properties = new LinkedHashMap<>();
			properties.put("ruleVersion", rule.version());
			properties.put("requiresLiveData", rule.requiresLiveData());
			properties.put("liveDataChecks", rule.liveDataChecks());
			item.put("properties", properties);
			ruleList.add(item);
		}
		final Map<String, Object> driver = new LinkedHashMap<>();
		driver.put("name", "sqlapp");
		driver.put("version", DdlRiskReport.producerVersion());
		driver.put("informationUri", "https://github.com/satotatsu/sqlapp");
		driver.put("rules", ruleList);

		final SchemaXmlLocator locator = SchemaXmlLocator.read(schemaFile);
		final Map<String, Object> artifact = artifactLocation(schemaFile, baseDirectory);
		final List<Object> results = new ArrayList<>();
		for (final DiagnosticFinding finding : findings) {
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("ruleId", finding.ruleId());
			putIndex(item, ruleIndexes, finding.ruleId());
			item.put("level", level(finding.effectiveSeverity()));
			item.put("message", Map.of("text", message(finding.target(), finding.reason(), finding.action())));
			item.put("locations", List.of(location(finding.target(), locator, artifact)));
			item.put("partialFingerprints", Map.of(FINGERPRINT_KEY, fingerprint(finding.ruleId(), finding.target())));
			if (finding.isSuppressed()) {
				final Map<String, Object> suppression = new LinkedHashMap<>();
				suppression.put("kind", "external");
				suppression.put("status", "accepted");
				suppression.put("justification",
						finding.suppression().reason() == null ? finding.suppression().id()
								: finding.suppression().reason());
				item.put("suppressions", List.of(suppression));
			}
			final Map<String, Object> properties = new LinkedHashMap<>();
			properties.put("outcome", RuleOutcome.RISK_DETECTED.name());
			properties.put("findingId", finding.id());
			properties.put("subjectId", finding.changeId());
			properties.put("evidence", finding.evidence().name());
			properties.put("defaultSeverity", finding.defaultSeverity().name());
			properties.put("liveDataVerification", finding.liveDataVerification().name());
			item.put("properties", properties);
			results.add(item);
		}
		for (final RuleEvaluation evaluation : evaluations) {
			if (evaluation.outcome() != RuleOutcome.INDETERMINATE) {
				continue;
			}
			final DiagnosticTarget target = targets.getOrDefault(evaluation.changeId(),
					new DiagnosticTarget(null, null, "OBJECT", null, null));
			final Map<String, Object> item = new LinkedHashMap<>();
			item.put("ruleId", evaluation.ruleId());
			putIndex(item, ruleIndexes, evaluation.ruleId());
			item.put("level", policy.failOnIndeterminate() ? "error" : "note");
			item.put("message", Map.of("text", message(target,
					"Could not decide: " + (evaluation.note() == null ? "the rule needs information that is missing."
							: evaluation.note()),
					null)));
			item.put("locations", List.of(location(target, locator, artifact)));
			item.put("partialFingerprints", Map.of(FINGERPRINT_KEY, fingerprint(evaluation.ruleId(), target)));
			final Map<String, Object> properties = new LinkedHashMap<>();
			properties.put("outcome", RuleOutcome.INDETERMINATE.name());
			properties.put("subjectId", evaluation.changeId());
			properties.put("evidence", evaluation.evidence().name());
			item.put("properties", properties);
			results.add(item);
		}

		final Map<String, Object> invocation = new LinkedHashMap<>();
		invocation.put("executionSuccessful", true);
		final List<Object> notifications = new ArrayList<>();
		for (final ConfigurationDiagnostic diagnostic : configurationDiagnostics) {
			final Map<String, Object> notification = new LinkedHashMap<>();
			notification.put("descriptor", Map.of("id", diagnostic.code()));
			notification.put("level", level(diagnostic.severity()));
			notification.put("message", Map.of("text", diagnostic.message()));
			notifications.add(notification);
		}
		if (!notifications.isEmpty()) {
			invocation.put("toolConfigurationNotifications", notifications);
		}
		final Map<String, Object> invocationProperties = new LinkedHashMap<>();
		invocationProperties.put("policyPassed", policyResult.passed());
		invocationProperties.put("policyReasons", policyResult.reasons());
		invocation.put("properties", invocationProperties);

		final Map<String, Object> run = new LinkedHashMap<>();
		run.put("tool", Map.of("driver", driver));
		run.put("automationDetails", Map.of("id", category));
		if (baseDirectory != null) {
			run.put("originalUriBaseIds", Map.of(BASE_ID, Map.of("uri", directoryUri(baseDirectory))));
		}
		run.put("invocations", List.of(invocation));
		run.put("results", results);
		final Map<String, Object> runProperties = new LinkedHashMap<>();
		runProperties.put("rulesetId", rulesetId);
		runProperties.put("rulesetVersion", rulesetVersion);
		runProperties.put("summary", summary);
		runProperties.put("notice", DdlRiskReport.NOTICE);
		run.put("properties", runProperties);

		final Map<String, Object> root = new LinkedHashMap<>();
		root.put("$schema", SCHEMA);
		root.put("version", VERSION);
		root.put("runs", List.of(run));
		return root;
	}

	private static void putIndex(final Map<String, Object> item, final Map<String, Integer> indexes,
			final String ruleId) {
		final Integer index = indexes.get(ruleId);
		if (index != null) {
			item.put("ruleIndex", index);
		}
	}

	static String level(final DiagnosticSeverity severity) {
		return switch (severity) {
		case ERROR -> "error";
		case WARNING -> "warning";
		case INFO -> "note";
		};
	}

	private static String message(final DiagnosticTarget target, final String reason, final String action) {
		final StringBuilder builder = new StringBuilder();
		builder.append(target.displayName().strip()).append(": ").append(reason);
		if (action != null && !action.isBlank()) {
			builder.append(' ').append(action);
		}
		return builder.toString();
	}

	static String fingerprint(final String ruleId, final DiagnosticTarget target) {
		return new FingerprintBuilder().add(ruleId).add(target.catalog()).add(target.schema()).add(target.type())
				.add(target.parent()).add(target.name()).sha256();
	}

	private static Map<String, Object> location(final DiagnosticTarget target, final SchemaXmlLocator locator,
			final Map<String, Object> artifact) {
		final Map<String, Object> physical = new LinkedHashMap<>();
		physical.put("artifactLocation", artifact);
		physical.put("region", Map.of("startLine", locator.line(target)));
		final Map<String, Object> location = new LinkedHashMap<>();
		location.put("physicalLocation", physical);
		final Map<String, Object> logical = new LinkedHashMap<>();
		final String name = qualifiedName(target);
		if (!name.isEmpty()) {
			logical.put("fullyQualifiedName", name);
		}
		logical.put("kind", target.type().toLowerCase(Locale.ROOT));
		location.put("logicalLocations", List.of(logical));
		return location;
	}

	private static String qualifiedName(final DiagnosticTarget target) {
		final String display = target.displayName();
		return display.substring(Math.min(display.length(), target.type().length() + 1));
	}

	static Map<String, Object> artifactLocation(final File file, final File baseDirectory) {
		final Path path = file.getAbsoluteFile().toPath().normalize();
		final Map<String, Object> artifact = new LinkedHashMap<>();
		if (baseDirectory != null) {
			final Path base = baseDirectory.getAbsoluteFile().toPath().normalize();
			if (path.startsWith(base) && !path.equals(base)) {
				final List<String> parts = new ArrayList<>();
				for (final Path part : base.relativize(path)) {
					parts.add(part.toString());
				}
				artifact.put("uri", encode(String.join("/", parts)));
				artifact.put("uriBaseId", BASE_ID);
				return artifact;
			}
		}
		artifact.put("uri", path.toUri().toString());
		return artifact;
	}

	private static String encode(final String relative) {
		try {
			return new URI(null, null, relative, null).getRawPath();
		} catch (final URISyntaxException e) {
			throw new IllegalArgumentException("Path cannot be written as a URI: " + relative, e);
		}
	}

	private static String directoryUri(final File directory) {
		final String uri = directory.getAbsoluteFile().toPath().normalize().toUri().toString();
		return uri.endsWith("/") ? uri : uri + "/";
	}

	/**
	 * Lines of the objects of a Schema XML file. Unreadable files give line 1 for
	 * every target.
	 */
	static final class SchemaXmlLocator {
		private record Node(String kind, String catalog, String schema, String table, String name, int line) {
		}

		private final List<Node> nodes;

		private SchemaXmlLocator(final List<Node> nodes) {
			this.nodes = nodes;
		}

		static SchemaXmlLocator read(final File file) {
			if (file == null || !file.isFile()) {
				return new SchemaXmlLocator(List.of());
			}
			final XMLInputFactory factory = XMLInputFactory.newFactory();
			factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
			factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
			final List<Node> nodes = new ArrayList<>();
			try (InputStream input = Files.newInputStream(file.toPath())) {
				final XMLStreamReader reader = factory.createXMLStreamReader(input);
				try {
					// Each entry: element name and its name attribute.
					final Deque<String[]> stack = new ArrayDeque<>();
					String catalog = null;
					String schema = null;
					String table = null;
					while (reader.hasNext()) {
						final int event = reader.next();
						if (event == XMLStreamConstants.START_ELEMENT) {
							final String element = reader.getLocalName();
							final String name = reader.getAttributeValue(null, "name");
							final int line = Math.max(1, reader.getLocation().getLineNumber());
							final String[] parent = stack.peek();
							final String[] grandParent = stack.size() >= 2 ? stack.toArray(new String[0][])[1] : null;
							final boolean childOfTable = grandParent != null && "table".equals(grandParent[0])
									&& stack.size() >= 2;
							if ("catalog".equals(element) && stack.isEmpty()) {
								catalog = name;
								nodes.add(new Node("CATALOG", null, null, null, name, line));
							} else if ("schema".equals(element) && (parent == null || "schemas".equals(parent[0]))) {
								schema = name;
								nodes.add(new Node("SCHEMA", catalog, null, null, name, line));
							} else if ("table".equals(element) && (parent == null || "tables".equals(parent[0]))) {
								table = name;
								nodes.add(new Node("TABLE", catalog, schema, null, name, line));
							} else if (childOfTable && name != null) {
								nodes.add(new Node("column".equals(element) ? "COLUMN" : "TABLE_CHILD", catalog,
										schema, table, name, line));
							} else if (parent != null && name != null && parent[0].endsWith("s")
									&& !"columns".equals(parent[0]) && table == null) {
								nodes.add(new Node(element.toUpperCase(Locale.ROOT), catalog, schema, null, name,
										line));
							}
							stack.push(new String[] { element, name });
						} else if (event == XMLStreamConstants.END_ELEMENT) {
							final String[] closed = stack.pop();
							if ("table".equals(closed[0]) && Objects.equals(closed[1], table)) {
								table = null;
							} else if ("schema".equals(closed[0])) {
								schema = null;
							}
						}
					}
				} finally {
					reader.close();
				}
			} catch (final IOException | XMLStreamException | RuntimeException e) {
				// The file was read before; a location is only a hint for reviewers.
				return new SchemaXmlLocator(nodes);
			}
			return new SchemaXmlLocator(nodes);
		}

		/** Line of the target, or of its nearest enclosing object, or 1. */
		int line(final DiagnosticTarget target) {
			final String type = target.type();
			if (target.parent() != null) {
				for (final Node node : nodes) {
					if (("COLUMN".equals(type) ? "COLUMN".equals(node.kind) : "TABLE_CHILD".equals(node.kind))
							&& same(target, node) && Objects.equals(target.parent(), node.table)
							&& matches(target.name(), node.name)) {
						return node.line;
					}
				}
				final Integer table = find("TABLE", target.catalog(), target.schema(), target.parent());
				if (table != null) {
					return table;
				}
			} else if (target.name() != null) {
				final String kind = switch (type) {
				case "CATALOG", "SCHEMA" -> null;
				default -> type;
				};
				if (kind != null) {
					final Integer line = find(kind, target.catalog(), target.schema(), target.name());
					if (line != null) {
						return line;
					}
				}
			}
			if (target.schema() != null) {
				for (final Node node : nodes) {
					if ("SCHEMA".equals(node.kind) && matches(target.catalog(), node.catalog)
							&& target.schema().equals(node.name)) {
						return node.line;
					}
				}
			}
			final String catalog = "CATALOG".equals(type) && target.name() != null ? target.name() : target.catalog();
			for (final Node node : nodes) {
				if ("CATALOG".equals(node.kind) && (catalog == null || catalog.equals(node.name))) {
					return node.line;
				}
			}
			return 1;
		}

		private Integer find(final String kind, final String catalog, final String schema, final String name) {
			for (final Node node : nodes) {
				if (kind.equals(node.kind) && matches(catalog, node.catalog) && matches(schema, node.schema)
						&& name.equals(node.name)) {
					return node.line;
				}
			}
			return null;
		}

		private static boolean same(final DiagnosticTarget target, final Node node) {
			return matches(target.catalog(), node.catalog) && matches(target.schema(), node.schema);
		}

		/** A value that is not given, on either side, matches any value. */
		private static boolean matches(final String expected, final String actual) {
			return expected == null || actual == null || expected.equals(actual);
		}
	}
}
