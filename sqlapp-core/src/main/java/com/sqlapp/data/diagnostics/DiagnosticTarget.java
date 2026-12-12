/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import java.util.Objects;

/**
 * Structured identity of a diagnosed object. The parts are compared exactly,
 * including case; {@code null} means "not set", never a wildcard. Names are
 * never joined with dots, so names that contain dots or quotes stay
 * unambiguous.
 *
 * @param catalog catalog name or {@code null}
 * @param schema  schema name or {@code null}
 * @param type    object type such as TABLE or COLUMN
 * @param parent  owning object name, for example the table of a column, or
 *                {@code null}
 * @param name    object name
 */
public record DiagnosticTarget(String catalog, String schema, String type, String parent, String name) {
	public DiagnosticTarget {
		Objects.requireNonNull(type, "type");
	}

	/** Human-readable form for messages only; never use it as an identifier. */
	public String displayName() {
		final StringBuilder builder = new StringBuilder();
		append(builder, catalog);
		append(builder, schema);
		append(builder, parent);
		append(builder, name);
		return type + " " + builder;
	}

	private static void append(final StringBuilder builder, final String part) {
		if (part == null) {
			return;
		}
		if (!builder.isEmpty()) {
			builder.append('.');
		}
		final boolean quote = part.isEmpty() || part.contains(".") || part.contains("\"") || !part.equals(part.strip());
		if (quote) {
			builder.append('"').append(part.replace("\"", "\"\"")).append('"');
		} else {
			builder.append(part);
		}
	}
}
