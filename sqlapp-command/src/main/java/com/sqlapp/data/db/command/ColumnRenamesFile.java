/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.sqlapp.data.schemas.ColumnRenameDeclaration;
import com.sqlapp.data.schemas.ColumnRenameDeclarationException;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.EqualsHandler;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads a column rename declaration file and applies it to an equals handler.
 *
 * <pre>
 * formatVersion: 1
 * columns:
 *   - table:
 *       catalog: null
 *       schema: PUBLIC
 *       name: CUSTOMERS
 *     from: FAX_NUMBER
 *     to: FAX
 *     note: Shortened while the fax screen was redesigned
 * </pre>
 *
 * Names are kept exactly as written, letter case and spaces included. A missing
 * or {@code null} catalog or schema means "not set", not "any". Unknown keys
 * are errors, and {@code tables:} is reserved for table renames.
 */
public final class ColumnRenamesFile {

	private static final YAMLMapper MAPPER = YAMLMapper.builder().build();

	private static final Set<String> ROOT_KEYS = Set.of("formatVersion", "columns", "tables");
	private static final Set<String> COLUMN_KEYS = Set.of("table", "from", "to", "note");
	private static final Set<String> TABLE_KEYS = Set.of("catalog", "schema", "name");

	private ColumnRenamesFile() {
	}

	/**
	 * @param file the declaration file
	 * @return the declarations
	 * @throws ColumnRenameDeclarationException for invalid content
	 * @throws UncheckedIOException             when the file cannot be read
	 */
	public static ColumnRenameDeclarations read(final File file) {
		final String text;
		try {
			text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
		} catch (final IOException e) {
			throw new UncheckedIOException("Column rename file cannot be read: " + file + ": " + e.getMessage(), e);
		}
		final JsonNode root;
		try {
			root = MAPPER.readTree(text);
		} catch (final JacksonException e) {
			throw new ColumnRenameDeclarationException(
					"Column rename file is not valid YAML: " + file + ": " + e.getOriginalMessage());
		}
		if (root == null || !root.isObject()) {
			throw new ColumnRenameDeclarationException("Column rename file must be a mapping: " + file);
		}
		final List<String> errors = new ArrayList<>();
		unknownKeys(root, ROOT_KEYS, "", errors);
		final JsonNode version = root.get("formatVersion");
		if (version == null || !version.isIntegralNumber() || version.asInt() != 1) {
			errors.add("formatVersion: 1 is required");
		}
		final JsonNode tables = root.get("tables");
		if (tables != null) {
			errors.add("tables: table renames are reserved for a later version and are not supported");
		}
		final List<ColumnRenameDeclaration> declarations = new ArrayList<>();
		final JsonNode columns = root.get("columns");
		if (columns != null && !columns.isNull()) {
			if (!columns.isArray()) {
				errors.add("columns: a list is required");
			} else {
				for (int i = 0; i < columns.size(); i++) {
					final ColumnRenameDeclaration declaration = column(columns.get(i), "columns[" + i + "]", errors);
					if (declaration != null) {
						declarations.add(declaration);
					}
				}
			}
		}
		if (errors.isEmpty()) {
			try {
				return ColumnRenameDeclarations.of(declarations);
			} catch (final ColumnRenameDeclarationException e) {
				errors.add(e.getMessage());
			}
		}
		throw new ColumnRenameDeclarationException("Column rename file has errors: " + file + System.lineSeparator()
				+ "  " + String.join(System.lineSeparator() + "  ", errors));
	}

	private static ColumnRenameDeclaration column(final JsonNode node, final String path, final List<String> errors) {
		if (node == null || !node.isObject()) {
			errors.add(path + ": a mapping with table, from and to is required");
			return null;
		}
		final int before = errors.size();
		unknownKeys(node, COLUMN_KEYS, path, errors);
		final JsonNode table = node.get("table");
		String catalog = null;
		String schema = null;
		String name = null;
		if (table == null || !table.isObject()) {
			errors.add(path + ".table: a mapping with name is required");
		} else {
			unknownKeys(table, TABLE_KEYS, path + ".table", errors);
			catalog = text(table, "catalog", path + ".table", false, errors);
			schema = text(table, "schema", path + ".table", false, errors);
			name = text(table, "name", path + ".table", true, errors);
		}
		final String from = text(node, "from", path, true, errors);
		final String to = text(node, "to", path, true, errors);
		final String note = text(node, "note", path, false, errors);
		if (errors.size() > before) {
			return null;
		}
		try {
			return new ColumnRenameDeclaration(catalog, schema, name, from, to, note);
		} catch (final ColumnRenameDeclarationException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	/** Exact text: letter case and surrounding spaces are kept. */
	private static String text(final JsonNode node, final String key, final String path, final boolean required,
			final List<String> errors) {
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

	private static void unknownKeys(final JsonNode node, final Set<String> keys, final String path,
			final List<String> errors) {
		for (final Iterator<String> names = node.propertyNames().iterator(); names.hasNext();) {
			final String name = names.next();
			if (!keys.contains(name)) {
				errors.add((path.isEmpty() ? name : path + "." + name) + ": unknown key");
			}
		}
	}

	/**
	 * @param value NONE, INFER or EXPLICIT, in any letter case
	 * @return the mode
	 */
	public static ColumnRenameDetection detection(final String value) {
		try {
			return ColumnRenameDetection.valueOf(value.strip().toUpperCase(Locale.ROOT));
		} catch (final IllegalArgumentException e) {
			throw new ColumnRenameDeclarationException(
					"columnRenameDetection must be NONE, INFER or EXPLICIT: " + value);
		}
	}

	/**
	 * Returns a copy of the handler with the rename settings applied, so that a
	 * shared handler is never changed.
	 *
	 * @param handler   the equals handler
	 * @param detection the mode, or {@code null} to keep the handler's mode
	 * @param file      the declaration file, or {@code null} to keep the handler's
	 *                  declarations
	 * @return the handler to diff with
	 * @throws ColumnRenameDeclarationException when declarations are set without
	 *                                          EXPLICIT
	 */
	public static EqualsHandler apply(final EqualsHandler handler, final ColumnRenameDetection detection,
			final File file) {
		final EqualsHandler result = handler.clone();
		if (detection != null) {
			result.setColumnRenameDetection(detection);
		}
		if (file != null) {
			result.setColumnRenameDeclarations(read(file));
		}
		result.validateColumnRenameSettings();
		return result;
	}
}
