/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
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
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.sqlapp.data.schemas.migration.MigrationModelReferences.Kind;
import com.sqlapp.data.schemas.migration.MigrationModelReferences.Reference;

/**
 * Validated, dependency-ordered set of models.
 * <p>
 * Dependencies come only from {@code ref} comments in the model SQL. Models
 * keep their declaration order wherever the dependencies allow it, so a plan
 * built from the same definitions is always executed in the same order.
 * </p>
 */
public final class MigrationModelPlan {
	private final List<MigrationModel> models;
	private final Map<String, MigrationModel> modelsByName;
	private final Map<String, MigrationModelSource> sources;
	private final Map<String, List<String>> dependencies;
	private final Map<String, List<String>> sourceDependencies;
	private final Map<String, String> fingerprints;
	private final String fingerprint;

	private MigrationModelPlan(final List<MigrationModel> ordered, final Map<String, MigrationModelSource> sources,
			final Map<String, List<String>> dependencies, final Map<String, List<String>> sourceDependencies) {
		this.models = List.copyOf(ordered);
		final Map<String, MigrationModel> byName = new LinkedHashMap<>();
		ordered.forEach(model -> byName.put(model.name(), model));
		this.modelsByName = java.util.Collections.unmodifiableMap(byName);
		this.sources = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sources));
		this.dependencies = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(dependencies));
		this.sourceDependencies = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sourceDependencies));
		final Map<String, String> nodeFingerprints = new LinkedHashMap<>();
		final StringBuilder all = new StringBuilder();
		for (final MigrationModel model : ordered) {
			final String value = fingerprint(model, sourceDependencies.get(model.name()), sources);
			nodeFingerprints.put(model.name(), value);
			all.append(model.name()).append('\n').append(value).append('\n').append(dependencies.get(model.name()))
					.append('\n');
		}
		this.fingerprints = java.util.Collections.unmodifiableMap(nodeFingerprints);
		this.fingerprint = sha256(all.toString());
	}

	/**
	 * Validates names and references and orders the models by dependency.
	 *
	 * @throws IllegalArgumentException for duplicate names, unknown references or
	 *                                  circular dependencies
	 */
	public static MigrationModelPlan of(final Collection<MigrationModel> models,
			final Collection<MigrationModelSource> sources) {
		Objects.requireNonNull(models, "models");
		final Map<String, MigrationModelSource> sourceMap = new LinkedHashMap<>();
		for (final MigrationModelSource source : sources == null ? List.<MigrationModelSource>of() : sources) {
			if (sourceMap.putIfAbsent(key(source.name()), source) != null) {
				throw new IllegalArgumentException("Duplicate source name: " + source.name());
			}
		}
		final Map<String, MigrationModel> modelMap = new LinkedHashMap<>();
		for (final MigrationModel model : models) {
			if (modelMap.putIfAbsent(key(model.name()), model) != null) {
				throw new IllegalArgumentException("Duplicate model name: " + model.name());
			}
			if (sourceMap.containsKey(key(model.name()))) {
				throw new IllegalArgumentException("A model and a source share the name: " + model.name());
			}
		}
		final Map<String, List<String>> dependencies = new LinkedHashMap<>();
		final Map<String, List<String>> sourceDependencies = new LinkedHashMap<>();
		for (final MigrationModel model : modelMap.values()) {
			final List<String> refs = new ArrayList<>();
			final List<String> sourceRefs = new ArrayList<>();
			for (final Reference reference : MigrationModelReferences.find(model.sql())) {
				final String name = target(reference, "Model " + model.name(), modelMap, sourceMap);
				if (reference.kind() == Kind.REF) {
					final MigrationModel target = modelMap.get(key(name));
					if (target == model) {
						if (!model.isIncremental()) {
							throw new IllegalArgumentException("Model references itself: " + model.name()
									+ ". Only an incremental model may read its own table.");
						}
						// Its existing table, not a dependency.
						continue;
					}
					if (!refs.contains(target.name())) {
						refs.add(target.name());
					}
				} else if (!sourceRefs.contains(name)) {
					sourceRefs.add(name);
				}
			}
			dependencies.put(model.name(), List.copyOf(refs));
			sourceDependencies.put(model.name(), List.copyOf(sourceRefs));
		}
		final Map<String, MigrationModelSource> sourcesByName = new LinkedHashMap<>();
		sourceMap.values().forEach(source -> sourcesByName.put(source.name(), source));
		return new MigrationModelPlan(order(modelMap.values(), dependencies), sourcesByName, dependencies,
				sourceDependencies);
	}

	/**
	 * Warnings for relations that model SQL reads by name without a reference:
	 * another model, its own table, or the table of a declared source. Such a read
	 * is not a dependency, so the build order and the lineage miss it. The check is
	 * lexical (names after {@code FROM}, {@code JOIN} and commas of a {@code FROM}
	 * list), so it can miss reads and never fails the plan.
	 */
	public List<String> warnings() {
		final Map<String, MigrationModel> models = modelsByKey();
		final List<String> warnings = new ArrayList<>();
		for (final MigrationModel model : this.models) {
			final java.util.Set<String> seen = new java.util.LinkedHashSet<>();
			for (final List<String> relation : MigrationModelReferences.directRelations(model.sql())) {
				final String text = String.join(".", relation);
				if (!seen.add(text.toLowerCase(java.util.Locale.ROOT))) {
					continue;
				}
				final String table = relation.getLast();
				final String schema = relation.size() > 1 ? relation.get(relation.size() - 2) : null;
				final MigrationModel target = models.get(key(table));
				if (target != null && (schema == null || target.schemaName() == null
						|| schema.equalsIgnoreCase(target.schemaName()))) {
					warnings.add("Model " + model.name() + " reads "
							+ (target == model ? "its own table" : "model " + target.name()) + " as " + text
							+ " without a reference, so "
							+ (target == model ? "the read is not checked"
									: "it is not a dependency and may be built later")
							+ ". Write /*$ref*/" + text + ".");
					continue;
				}
				for (final MigrationModelSource source : sources.values()) {
					if (source.tableName() != null && source.tableName().equalsIgnoreCase(table)
							&& (schema == null || schema.equalsIgnoreCase(source.schemaName()))) {
						warnings.add("Model " + model.name() + " reads the table of source " + source.name() + " as "
								+ text + " without a reference, so the lineage misses it. Write /*$source*/" + text
								+ ".");
						break;
					}
				}
			}
		}
		return List.copyOf(warnings);
	}

	/**
	 * Name of the model or source a reference reads. Short references take the
	 * model name from the last placeholder part, or match a source by its name or
	 * its declared table; a schema in the placeholder must match the model schema.
	 *
	 * @throws IllegalArgumentException when nothing or more than one source matches
	 */
	public String target(final Reference reference) {
		return target(reference, "SQL", modelsByKey(), sourcesByKey());
	}

	/**
	 * Validates the references of SQL that is not a model, such as a data test
	 * query, against this plan.
	 */
	public void checkReferences(final String sql, final String owner) {
		for (final Reference reference : MigrationModelReferences.find(sql)) {
			target(reference, owner, modelsByKey(), sourcesByKey());
		}
	}

	private Map<String, MigrationModel> modelsByKey() {
		final Map<String, MigrationModel> map = new LinkedHashMap<>();
		models.forEach(model -> map.put(key(model.name()), model));
		return map;
	}

	private Map<String, MigrationModelSource> sourcesByKey() {
		final Map<String, MigrationModelSource> map = new LinkedHashMap<>();
		sources.values().forEach(source -> map.put(key(source.name()), source));
		return map;
	}

	private static String target(final Reference reference, final String owner,
			final Map<String, MigrationModel> models, final Map<String, MigrationModelSource> sources) {
		if (reference.kind() == Kind.REF) {
			final String name = reference.isShort() ? reference.placeholder().getLast() : reference.name();
			final MigrationModel target = models.get(key(name));
			if (target == null) {
				throw new IllegalArgumentException(owner + " references an unknown model: " + name
						+ (sources.containsKey(key(name)) ? " (it is a source; use /*$source('" + name + "')*/)" : ""));
			}
			if (reference.isShort() && reference.placeholder().size() > 1 && target.schemaName() != null && !reference
					.placeholder().get(reference.placeholder().size() - 2).equalsIgnoreCase(target.schemaName())) {
				throw new IllegalArgumentException(owner + " reads model " + target.name() + " through placeholder "
						+ reference.placeholderText() + ", but the model is built in schema " + target.schemaName()
						+ ". Correct the placeholder, or name the model with /*$ref('" + target.name() + "')*/.");
			}
			return target.name();
		}
		if (!reference.isShort()) {
			final MigrationModelSource target = sources.get(key(reference.name()));
			if (target == null) {
				throw new IllegalArgumentException(owner + " references an unknown source: " + reference.name()
						+ (models.containsKey(key(reference.name()))
								? " (it is a model; use /*$ref('" + reference.name() + "')*/)"
								: ""));
			}
			return target.name();
		}
		final List<String> placeholder = reference.placeholder();
		if (placeholder.size() == 1) {
			final MigrationModelSource named = sources.get(key(placeholder.getFirst()));
			if (named != null) {
				return named.name();
			}
		}
		final String table = placeholder.getLast();
		final String schema = placeholder.size() > 1 ? placeholder.get(placeholder.size() - 2) : null;
		final List<MigrationModelSource> matches = sources.values().stream()
				.filter(source -> source.tableName() != null && source.tableName().equalsIgnoreCase(table)
						&& (schema == null || schema.equalsIgnoreCase(source.schemaName())))
				.toList();
		if (matches.size() == 1) {
			return matches.getFirst().name();
		}
		if (matches.isEmpty()) {
			throw new IllegalArgumentException(
					owner + " reads an undeclared source through placeholder " + reference.placeholderText()
							+ ". Declare a source with that name or table, or name it with" + " /*$source('name')*/."
							+ (models.containsKey(key(table)) ? " It is a model; use /*$ref*/." : ""));
		}
		throw new IllegalArgumentException(
				owner + " reads placeholder " + reference.placeholderText() + ", which matches several sources: "
						+ String.join(", ", matches.stream().map(MigrationModelSource::name).toList())
						+ ". Qualify the placeholder with the schema or name the source with /*$source('name')*/.");
	}

	private static List<MigrationModel> order(final Collection<MigrationModel> models,
			final Map<String, List<String>> dependencies) {
		final List<MigrationModel> ordered = new ArrayList<>(models.size());
		final Set<String> done = new LinkedHashSet<>();
		final List<MigrationModel> remaining = new ArrayList<>(models);
		while (!remaining.isEmpty()) {
			boolean progressed = false;
			for (final var iterator = remaining.iterator(); iterator.hasNext();) {
				final MigrationModel model = iterator.next();
				if (done.containsAll(dependencies.get(model.name()))) {
					ordered.add(model);
					done.add(model.name());
					iterator.remove();
					progressed = true;
				}
			}
			if (!progressed) {
				throw new IllegalArgumentException("Circular model dependency: " + cycle(remaining, dependencies));
			}
		}
		return ordered;
	}

	private static String cycle(final List<MigrationModel> remaining, final Map<String, List<String>> dependencies) {
		final Set<String> names = new LinkedHashSet<>();
		remaining.forEach(model -> names.add(model.name()));
		final List<String> path = new ArrayList<>();
		String current = remaining.getFirst().name();
		while (!path.contains(current)) {
			path.add(current);
			current = dependencies.get(current).stream().filter(names::contains).findFirst().orElseThrow();
		}
		final List<String> loop = new ArrayList<>(path.subList(path.indexOf(current), path.size()));
		loop.add(current);
		return String.join(" -> ", loop);
	}

	/** Models in execution order. */
	public List<MigrationModel> models() {
		return models;
	}

	public MigrationModel model(final String name) {
		final MigrationModel model = modelsByName.get(name);
		if (model != null) {
			return model;
		}
		return models.stream().filter(candidate -> candidate.name().equalsIgnoreCase(name)).findFirst()
				.orElseThrow(() -> new IllegalArgumentException("Unknown model: " + name));
	}

	public Map<String, MigrationModelSource> sources() {
		return sources;
	}

	public MigrationModelSource source(final String name) {
		final MigrationModelSource source = sources.get(name);
		if (source != null) {
			return source;
		}
		return sources.values().stream().filter(candidate -> candidate.name().equalsIgnoreCase(name)).findFirst()
				.orElseThrow(() -> new IllegalArgumentException("Unknown source: " + name));
	}

	/** Model names directly referenced by the model. */
	public List<String> dependencies(final String model) {
		return dependencies.get(model(model).name());
	}

	/** Source names directly referenced by the model. */
	public List<String> sourceDependencies(final String model) {
		return sourceDependencies.get(model(model).name());
	}

	/**
	 * Fingerprint of the model and of everything its rows are computed from: its
	 * definition and source definitions and, transitively, those of every upstream
	 * model. Source rows are not included. An incremental table built under a
	 * different lineage fingerprint holds rows computed by other definitions.
	 */
	public String lineageFingerprint(final String model) {
		final StringBuilder value = new StringBuilder();
		final Set<String> visited = new java.util.TreeSet<>();
		collectLineage(model(model).name(), visited);
		for (final String name : visited) {
			value.append(name).append('=').append(fingerprints.get(name)).append('\n');
		}
		return sha256(value.toString());
	}

	private void collectLineage(final String name, final Set<String> visited) {
		if (visited.add(name)) {
			for (final String upstream : dependencies.get(name)) {
				collectLineage(upstream, visited);
			}
		}
	}

	/** Fingerprint of every model definition, its sources and its dependencies. */
	public String fingerprint() {
		return fingerprint;
	}

	/**
	 * State artifact for selective execution. A node changes when its SQL,
	 * materialization, parameters, schema or one of its source definitions changes.
	 */
	public MigrationNodeManifest nodeManifest() {
		final Map<String, MigrationNodeManifest.Node> nodes = new LinkedHashMap<>();
		for (final MigrationModel model : models) {
			nodes.put(model.name(), new MigrationNodeManifest.Node(model.name(), fingerprints.get(model.name()),
					dependencies.get(model.name())));
		}
		return new MigrationNodeManifest(MigrationNodeManifest.CURRENT_VERSION, fingerprint, nodes);
	}

	/** Names of added or modified models and all of their downstream models. */
	public Set<String> modifiedAndDownstream(final MigrationNodeManifest previous) {
		return MigrationNodeStateSelector.modifiedAndDownstream(previous, nodeManifest()).selected();
	}

	/**
	 * Returns the selected models in execution order. Unselected upstream models
	 * are expected to exist already in the execution engine.
	 */
	public List<MigrationModel> select(final Set<String> names) {
		Objects.requireNonNull(names, "names");
		final Set<String> resolved = new LinkedHashSet<>();
		names.forEach(name -> resolved.add(model(name).name()));
		return models.stream().filter(model -> resolved.contains(model.name())).toList();
	}

	private static String fingerprint(final MigrationModel model, final List<String> sourceNames,
			final Map<String, MigrationModelSource> sources) {
		final StringBuilder value = new StringBuilder();
		value.append("name=").append(model.name()).append('\n');
		value.append("schema=").append(model.schemaName()).append('\n');
		value.append("materialization=").append(model.materialization()).append('\n');
		value.append("parameters=").append(model.parameters()).append('\n');
		if (model.storage() != MigrationModel.Storage.DEFAULT)
			value.append("storage=").append(model.storage()).append('\n');
		for (final MigrationModelColumn column : model.columns()) {
			value.append("column=").append(column.name()).append(' ').append(column.typeText())
					.append(column.notNull() ? " NOT NULL" : "").append('\n');
		}
		if (!model.primaryKey().isEmpty()) {
			value.append("primaryKey=").append(model.primaryKey()).append('\n');
		}
		for (final String name : sourceNames) {
			value.append("source=").append(sources.get(name).definition()).append('\n');
		}
		value.append("sql=").append(model.sql().replace("\r\n", "\n"));
		return sha256(value.toString());
	}

	private static String sha256(final String value) {
		try {
			return "sha256:" + HexFormat.of()
					.formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String key(final String name) {
		return name.toLowerCase(java.util.Locale.ROOT);
	}
}
