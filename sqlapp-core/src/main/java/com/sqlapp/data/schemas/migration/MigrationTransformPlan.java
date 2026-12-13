/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.migration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * SQL models and hierarchical tree steps in one dependency order (sqlapp
 * Transform delivery 2). A model or step that reads a source whose table a step
 * writes depends on that step; a step depends on the models and sources it
 * reads. Ambiguous writers and cycles are rejected when the plan is built,
 * before any change.
 */
public final class MigrationTransformPlan {

	/** A node of the plan: a SQL model or a tree step. */
	public sealed interface Node {
		String name();
	}

	public record ModelNode(MigrationModel model) implements Node {
		@Override
		public String name() {
			return model.name();
		}
	}

	public record StepNode(MigrationTreeStep step) implements Node {
		@Override
		public String name() {
			return step.name();
		}
	}

	private final MigrationModelPlan models;
	private final List<Node> nodes;
	private final Map<String, List<String>> dependencies;
	private final String fingerprint;

	private MigrationTransformPlan(MigrationModelPlan models, List<Node> nodes, Map<String, List<String>> dependencies) {
		this.models = models;
		this.nodes = List.copyOf(nodes);
		this.dependencies = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(dependencies));
		StringBuilder all = new StringBuilder(models.fingerprint()).append('\n');
		for (Node node : nodes) {
			if (node instanceof StepNode step) {
				all.append(step.step().definition()).append('\n').append(dependencies.get(step.name())).append('\n');
			}
		}
		// Without steps the plan is the model plan, with its fingerprint.
		this.fingerprint = nodes.stream().anyMatch(StepNode.class::isInstance) ? sha256(all.toString())
				: models.fingerprint();
	}

	/** A plan without steps. */
	public static MigrationTransformPlan of(MigrationModelPlan models) {
		return of(models, List.of());
	}

	/**
	 * @throws IllegalArgumentException for duplicate or unknown names, ambiguous
	 *                                  writers, an incremental model downstream of
	 *                                  a step, or a cycle
	 */
	public static MigrationTransformPlan of(MigrationModelPlan models, Collection<MigrationTreeStep> steps) {
		Objects.requireNonNull(models, "models");
		Map<String, MigrationTreeStep> stepsByKey = new LinkedHashMap<>();
		for (MigrationTreeStep step : steps == null ? List.<MigrationTreeStep>of() : steps) {
			String key = key(step.name());
			if (stepsByKey.putIfAbsent(key, step) != null)
				throw new IllegalArgumentException("Duplicate step name: " + step.name());
			if (has(models, step.name()))
				throw new IllegalArgumentException("A step shares its name with a model or source: " + step.name());
		}
		// Writers of each table.
		Map<String, MigrationTreeStep> writers = new LinkedHashMap<>();
		for (MigrationTreeStep step : stepsByKey.values()) {
			for (MigrationTreeStep.TableName table : step.writes()) {
				for (var other : writers.entrySet()) {
					if (sameTable(other.getKey(), table) && other.getValue() != step)
						throw new IllegalArgumentException(
								"Table " + table + " is written by steps " + other.getValue().name() + " and "
										+ step.name() + "; a table has one writer");
				}
				writers.put(tableKey(table), step);
				for (MigrationModel model : models.models()) {
					if (sameTable(tableKey(model.schemaName(), model.name()), table))
						throw new IllegalArgumentException("Step " + step.name() + " writes " + table
								+ ", the output of model " + model.name() + "; a table has one writer");
				}
			}
		}
		Map<String, List<String>> dependencies = new LinkedHashMap<>();
		for (MigrationModel model : models.models()) {
			List<String> upstream = new ArrayList<>(models.dependencies(model.name()));
			for (String source : models.sourceDependencies(model.name())) {
				MigrationTreeStep writer = writer(writers, models.source(source));
				if (writer != null && !upstream.contains(writer.name()))
					upstream.add(writer.name());
			}
			dependencies.put(model.name(), upstream);
		}
		for (MigrationTreeStep step : stepsByKey.values()) {
			List<String> upstream = new ArrayList<>();
			for (String read : step.reads()) {
				String resolved;
				MigrationTreeStep writer = null;
				if (models.models().stream().anyMatch(m -> m.name().equalsIgnoreCase(read))) {
					resolved = models.model(read).name();
				} else if (models.sources().values().stream().anyMatch(s -> s.name().equalsIgnoreCase(read))) {
					writer = writer(writers, models.source(read));
					resolved = writer == null ? null : writer.name();
				} else {
					throw new IllegalArgumentException("Step " + step.name() + " reads " + read
							+ ", which is neither a model nor a source of the plan");
				}
				if (writer == step)
					throw new IllegalArgumentException("Step " + step.name() + " reads source " + read
							+ ", which is a table it writes itself");
				if (resolved != null && !upstream.contains(resolved))
					upstream.add(resolved);
			}
			dependencies.put(step.name(), upstream);
		}
		List<Node> all = new ArrayList<>();
		models.models().forEach(m -> all.add(new ModelNode(m)));
		stepsByKey.values().forEach(s -> all.add(new StepNode(s)));
		List<Node> ordered = order(all, dependencies);
		// The lineage of an incremental model does not cover the Java logic of a step.
		Set<String> belowSteps = new LinkedHashSet<>();
		for (Node node : ordered) {
			if (node instanceof StepNode
					|| dependencies.get(node.name()).stream().anyMatch(belowSteps::contains))
				belowSteps.add(node.name());
			if (node instanceof ModelNode model && model.model().isIncremental() && belowSteps.contains(node.name()))
				throw new IllegalArgumentException("Incremental model " + node.name()
						+ " reads the output of a tree step; its lineage cannot cover the step's Java logic yet."
						+ " Make it a TABLE model");
		}
		return new MigrationTransformPlan(models, ordered, dependencies);
	}

	private static boolean has(MigrationModelPlan models, String name) {
		return models.models().stream().anyMatch(m -> m.name().equalsIgnoreCase(name))
				|| models.sources().values().stream().anyMatch(s -> s.name().equalsIgnoreCase(name));
	}

	private static MigrationTreeStep writer(Map<String, MigrationTreeStep> writers, MigrationModelSource source) {
		if (source.isFile())
			return null;
		for (var writer : writers.entrySet()) {
			if (sameTable(writer.getKey(), new MigrationTreeStep.TableName(source.schemaName(), source.tableName())))
				return writer.getValue();
		}
		return null;
	}

	/**
	 * Table names compared without case; an unqualified name matches any schema.
	 * The comparison errs towards a dependency or a rejection.
	 */
	private static boolean sameTable(String key, MigrationTreeStep.TableName table) {
		String other = tableKey(table);
		String[] a = key.split("\u0000", -1), b = other.split("\u0000", -1);
		return a[1].equals(b[1]) && (a[0].isEmpty() || b[0].isEmpty() || a[0].equals(b[0]));
	}

	private static String tableKey(MigrationTreeStep.TableName table) {
		return tableKey(table.schemaName(), table.tableName());
	}

	private static String tableKey(String schema, String table) {
		return (schema == null ? "" : unquote(schema)) + "\u0000" + unquote(table);
	}

	private static String unquote(String name) {
		String value = name.length() > 1 && (name.startsWith("\"") && name.endsWith("\"")
				|| name.startsWith("`") && name.endsWith("`") || name.startsWith("[") && name.endsWith("]"))
						? name.substring(1, name.length() - 1)
						: name;
		return value.toLowerCase(Locale.ROOT);
	}

	private static List<Node> order(List<Node> all, Map<String, List<String>> dependencies) {
		List<Node> ordered = new ArrayList<>();
		Set<String> done = new LinkedHashSet<>();
		List<Node> remaining = new ArrayList<>(all);
		while (!remaining.isEmpty()) {
			boolean progressed = false;
			for (var iterator = remaining.iterator(); iterator.hasNext();) {
				Node node = iterator.next();
				if (done.containsAll(dependencies.get(node.name()))) {
					ordered.add(node);
					done.add(node.name());
					iterator.remove();
					progressed = true;
				}
			}
			if (!progressed)
				throw new IllegalArgumentException("Circular dependency between models and steps: "
						+ cycle(remaining, dependencies));
		}
		return ordered;
	}

	private static String cycle(List<Node> remaining, Map<String, List<String>> dependencies) {
		Set<String> names = new LinkedHashSet<>();
		remaining.forEach(node -> names.add(node.name()));
		List<String> path = new ArrayList<>();
		String current = remaining.getFirst().name();
		while (!path.contains(current)) {
			path.add(current);
			current = dependencies.get(current).stream().filter(names::contains).findFirst().orElseThrow();
		}
		List<String> loop = new ArrayList<>(path.subList(path.indexOf(current), path.size()));
		loop.add(current);
		return String.join(" -> ", loop);
	}

	/** The SQL models, sources and their own order. */
	public MigrationModelPlan models() {
		return models;
	}

	/** Models and steps in execution order. */
	public List<Node> nodes() {
		return nodes;
	}

	/** The steps in execution order. */
	public List<MigrationTreeStep> steps() {
		return nodes.stream().filter(StepNode.class::isInstance).map(n -> ((StepNode) n).step()).toList();
	}

	/** Names of the models and steps that the node reads directly. */
	public List<String> dependencies(String name) {
		List<String> value = dependencies.get(node(name).name());
		return value;
	}

	public Node node(String name) {
		return nodes.stream().filter(n -> n.name().equals(name)).findFirst()
				.or(() -> nodes.stream().filter(n -> n.name().equalsIgnoreCase(name)).findFirst())
				.orElseThrow(() -> new IllegalArgumentException("Unknown model or step: " + name));
	}

	/** Fingerprint of the model plan and of every step definition. */
	public String fingerprint() {
		return fingerprint;
	}

	/**
	 * State artifact for selective execution. A model node keeps its model-plan
	 * fingerprint; a step node changes when its definition (version, reads,
	 * writes, replacement, parameters, logic) changes. Dependencies include steps.
	 */
	public MigrationNodeManifest nodeManifest() {
		Map<String, MigrationNodeManifest.Node> modelNodes = models.nodeManifest().nodes();
		Map<String, MigrationNodeManifest.Node> result = new LinkedHashMap<>();
		for (Node node : nodes) {
			String fingerprint = node instanceof StepNode step ? sha256(step.step().definition())
					: modelNodes.get(node.name()).fingerprint();
			result.put(node.name(), new MigrationNodeManifest.Node(node.name(), fingerprint, dependencies.get(node.name())));
		}
		return new MigrationNodeManifest(MigrationNodeManifest.CURRENT_VERSION, fingerprint, result);
	}

	/** Names of added or modified models and steps and of everything downstream. */
	public Set<String> modifiedAndDownstream(MigrationNodeManifest previous) {
		return MigrationNodeStateSelector.modifiedAndDownstream(previous, nodeManifest()).selected();
	}

	/**
	 * The named nodes and everything downstream of them, in execution order.
	 * Upstream nodes are never added; their outputs must exist already.
	 */
	public List<Node> selectWithDownstream(Set<String> names) {
		Set<String> selected = new LinkedHashSet<>();
		names.forEach(name -> selected.add(node(name).name()));
		for (Node node : nodes) {
			if (dependencies.get(node.name()).stream().anyMatch(selected::contains))
				selected.add(node.name());
		}
		return nodes.stream().filter(n -> selected.contains(n.name())).toList();
	}

	private static String key(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	private static String sha256(String value) {
		try {
			return "sha256:" + HexFormat.of()
					.formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
