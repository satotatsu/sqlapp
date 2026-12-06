/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

/**
 * Native type expressions are retained verbatim; only outer wrappers are
 * unwrapped.
 */
public final class ClickHouseTypes {
	private ClickHouseTypes() {
	}

	public static void validate(final String type) {
		if (type == null || type.isBlank())
			throw new IllegalArgumentException("ClickHouse type is required");
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < type.length(); i++) {
			char c = type.charAt(i);
			if (quote != 0) {
				if (c == '\\') {
					if (++i == type.length())
						throw new IllegalArgumentException("Incomplete type escape: " + type);
				} else if (c == quote) {
					if (i + 1 < type.length() && type.charAt(i + 1) == quote)
						i++;
					else
						quote = 0;
				}
			} else if (c == '\'' || c == '`' || c == '"')
				quote = c;
			else if (c == '(')
				depth++;
			else if (c == ')' && --depth < 0)
				throw new IllegalArgumentException("Unbalanced ClickHouse type: " + type);
			else if (c == ';' || c == '/' || c == '-' || c == '\n' || c == '\r')
				// Enum values may be negative; permit a minus only before digits.
				if (c != '-' || i + 1 == type.length() || !Character.isDigit(type.charAt(i + 1)))
					throw new IllegalArgumentException("Invalid ClickHouse type: " + type);
		}
		if (depth != 0 || quote != 0 || !type.matches("[A-Za-z][A-Za-z0-9_]*(?:\\s*\\(.*\\))?"))
			throw new IllegalArgumentException("Invalid ClickHouse type: " + type);
	}

	private static String unwrap(final String type, final String wrapper) {
		String text = type.strip();
		String prefix = wrapper + "(";
		return text.startsWith(prefix) && text.endsWith(")")
				? text.substring(prefix.length(), text.length() - 1).strip()
				: null;
	}

	public static boolean nullable(final String type) {
		String text = type.strip();
		String low = unwrap(text, "LowCardinality");
		return unwrap(low == null ? text : low, "Nullable") != null;
	}

	public static String scalarType(final String type) {
		String text = type.strip();
		for (;;) {
			String inner = unwrap(text, "Nullable");
			if (inner == null)
				inner = unwrap(text, "LowCardinality");
			if (inner == null)
				break;
			text = inner;
		}
		if (text.startsWith("DateTime64("))
			return "DateTime64";
		if (text.startsWith("DateTime("))
			return "DateTime64";
		if (text.equals("DateTime"))
			return "DateTime64";
		if (text.equals("Date32"))
			return "Date";
		if (text.startsWith("FixedString("))
			return "String";
		if (text.startsWith("Decimal("))
			return "Decimal";
		// Complex and unknown types use OTHER, including 256-bit integers and
		// specialized Decimal32/64/128/256 types. Their native values stay intact.
		return text;
	}

	public static boolean cannotBeNullable(final String type) {
		String text = type.strip();
		return text.startsWith("Array(") || text.startsWith("Map(") || text.startsWith("Tuple(")
				|| text.startsWith("Nested(") || text.startsWith("AggregateFunction(");
	}
}
