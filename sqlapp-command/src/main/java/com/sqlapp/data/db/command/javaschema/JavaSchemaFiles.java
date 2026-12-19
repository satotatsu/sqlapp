/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.javaschema;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.sqlapp.exceptions.CommandException;
import com.sqlapp.jdbc.client.ManagedScope;
import com.sqlapp.jdbc.client.ManagedScope.ManagedTable;
import com.sqlapp.jdbc.client.SchemaDrop;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The YAML files of Java schema declarations. Unknown keys are errors and names
 * are kept exactly as written.
 *
 * <pre>
 * # Managed scope, written by the command and kept under version control
 * formatVersion: 1
 * tables:
 *   - schema: PUBLIC
 *     name: EMP
 *     columns: [ID, NAME]
 *     constraints: [PK_EMP]
 *     indexes: []
 *
 * # Drops, written by hand
 * formatVersion: 1
 * drops:
 *   - kind: COLUMN      # TABLE, COLUMN, CONSTRAINT or INDEX
 *     schema: PUBLIC    # optional when the table name is unique
 *     table: EMP
 *     name: STATUS      # not for TABLE
 * </pre>
 */
public final class JavaSchemaFiles {

	private static final YAMLMapper MAPPER = YAMLMapper.builder().build();

	private JavaSchemaFiles() {
	}

	/** Reads a managed scope file. */
	public static ManagedScope readScope(final File file) {
		final Reader reader = new Reader(file, "Managed scope file");
		final List<ManagedTable> tables = new ArrayList<>();
		for (final Entry entry : reader.entries("tables",
				Set.of("catalog", "schema", "name", "columns", "constraints", "indexes"))) {
			final String name = entry.text("name", true);
			final ManagedTable table = new ManagedTable(entry.text("catalog", false), entry.text("schema", false),
					name == null ? "" : name, entry.names("columns"), entry.names("constraints"), entry.names("indexes"));
			if (tables.stream().anyMatch(t -> t.displayName().equals(table.displayName()))) {
				reader.errors.add(entry.path + ": table " + table.displayName() + " is listed twice");
			}
			tables.add(table);
		}
		reader.failOnErrors();
		return new ManagedScope(tables);
	}

	/** Reads a drop file. */
	public static List<SchemaDrop> readDrops(final File file) {
		final Reader reader = new Reader(file, "Drop file");
		final List<SchemaDrop> drops = new ArrayList<>();
		for (final Entry entry : reader.entries("drops", Set.of("kind", "catalog", "schema", "table", "name"))) {
			final String kind = entry.text("kind", true);
			final String table = entry.text("table", true);
			final String name = entry.text("name", false);
			if (kind != null && table != null) {
				try {
					drops.add(new SchemaDrop(entry.text("catalog", false), entry.text("schema", false), table,
							SchemaDrop.Kind.valueOf(kind.toUpperCase(Locale.ROOT)), name));
				} catch (final IllegalArgumentException e) {
					reader.errors.add(entry.path + ": kind must be TABLE without a name, or COLUMN, CONSTRAINT or INDEX"
							+ " with a name");
				}
			}
		}
		reader.failOnErrors();
		return drops;
	}

	/** The text of a managed scope file. */
	public static String toYaml(final ManagedScope scope) {
		final Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", 1);
		root.put("tables", scope.tables().stream().map(table -> {
			final Map<String, Object> map = new LinkedHashMap<>();
			if (table.catalog() != null) {
				map.put("catalog", table.catalog());
			}
			if (table.schema() != null) {
				map.put("schema", table.schema());
			}
			map.put("name", table.name());
			map.put("columns", table.columns());
			map.put("constraints", table.constraints());
			map.put("indexes", table.indexes());
			return map;
		}).toList());
		return MAPPER.writeValueAsString(root).replace("\r\n", "\n");
	}

	private static final class Reader {
		private final File file;
		private final String what;
		private final JsonNode root;
		private final List<String> errors = new ArrayList<>();

		Reader(final File file, final String what) {
			this.file = file;
			this.what = what;
			final String text;
			try {
				text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
			} catch (final IOException e) {
				throw new UncheckedIOException(what + " cannot be read: " + file, e);
			}
			try {
				this.root = MAPPER.readTree(text);
			} catch (final JacksonException e) {
				throw new CommandException(what + " is not valid YAML: " + file + ": " + e.getOriginalMessage(), e);
			}
			if (root == null || !root.isObject()) {
				throw new CommandException(what + " must be a mapping: " + file);
			}
		}

		List<Entry> entries(final String key, final Set<String> keys) {
			for (final String name : root.propertyNames()) {
				if (!name.equals("formatVersion") && !name.equals(key)) {
					errors.add(name + ": unknown key");
				}
			}
			final JsonNode version = root.get("formatVersion");
			if (version == null || !version.isIntegralNumber() || version.asInt() != 1) {
				errors.add("formatVersion: 1 is required");
			}
			final JsonNode list = root.get(key);
			final List<Entry> entries = new ArrayList<>();
			if (list == null || !list.isArray()) {
				errors.add(key + ": a list is required");
				return entries;
			}
			for (int i = 0; i < list.size(); i++) {
				final String path = key + "[" + i + "]";
				if (!list.get(i).isObject()) {
					errors.add(path + ": a mapping is required");
					continue;
				}
				for (final String name : list.get(i).propertyNames()) {
					if (!keys.contains(name)) {
						errors.add(path + "." + name + ": unknown key");
					}
				}
				entries.add(new Entry(path, list.get(i), errors));
			}
			return entries;
		}

		void failOnErrors() {
			if (!errors.isEmpty()) {
				final String separator = System.lineSeparator() + "  ";
				throw new CommandException(
						what + " has errors: " + file + separator + String.join(separator, errors));
			}
		}
	}

	private record Entry(String path, JsonNode node, List<String> errors) {

		String text(final String key, final boolean required) {
			final JsonNode value = node.get(key);
			if (value == null || value.isNull()) {
				if (required) {
					errors.add(path + "." + key + ": required");
				}
				return null;
			}
			if (!value.isString() || value.asString().isEmpty()) {
				errors.add(path + "." + key + ": a text is required: " + value);
				return null;
			}
			return value.asString();
		}

		List<String> names(final String key) {
			final JsonNode value = node.get(key);
			final List<String> names = new ArrayList<>();
			if (value == null || !value.isArray()) {
				errors.add(path + "." + key + ": a list is required");
				return names;
			}
			for (final JsonNode name : value) {
				if (!name.isString()) {
					errors.add(path + "." + key + ": a list of texts is required: " + name);
				} else {
					names.add(name.asString());
				}
			}
			return names;
		}
	}
}
