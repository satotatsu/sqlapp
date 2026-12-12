package com.sqlapp.data.db.dialect.postgres.partition;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a partition key written by {@code pg_get_partkeydef(oid)}, such as
 * {@code RANGE (a, b)}, {@code LIST ("Case Key" COLLATE "C")} or
 * {@code HASH ((abs(id)))}.
 */
public final class PostgresPartitionKeyParser {

	private PostgresPartitionKeyParser() {
	}

	/**
	 * One element of a partition key.
	 *
	 * @param text       element text as written by PostgreSQL
	 * @param columnName unquoted column name, or {@code null} for an expression
	 */
	public record Element(String text, String columnName) {
		public boolean isColumn() {
			return columnName != null;
		}
	}

	private static final String IDENTIFIER = "(?:\"(?:[^\"]|\"\")+\"|[A-Za-z_][A-Za-z0-9_$]*)";
	private static final String QUALIFIED = IDENTIFIER + "(?:\\." + IDENTIFIER + ")*";
	/** A column, an optional COLLATE and an optional operator class. */
	private static final Pattern COLUMN = Pattern.compile(
			"(?<name>" + IDENTIFIER + ")(?:\\s+COLLATE\\s+" + QUALIFIED + ")?(?:\\s+" + QUALIFIED + ")?",
			Pattern.CASE_INSENSITIVE);

	/**
	 * @param definition partition key definition
	 * @return the elements, or an empty list when the definition cannot be read
	 */
	public static List<Element> parse(String definition) {
		if (definition == null) {
			return List.of();
		}
		int open = definition.indexOf('(');
		int close = definition.lastIndexOf(')');
		if (open < 0 || close <= open) {
			return List.of();
		}
		List<Element> elements = new ArrayList<>();
		for (String text : split(definition.substring(open + 1, close))) {
			elements.add(element(text));
		}
		return elements;
	}

	private static Element element(String text) {
		Matcher matcher = COLUMN.matcher(text);
		if (matcher.matches()) {
			String name = matcher.group("name");
			if (name.startsWith("\"")) {
				name = name.substring(1, name.length() - 1).replace("\"\"", "\"");
			}
			return new Element(text, name);
		}
		return new Element(text, null);
	}

	private static List<String> split(String text) {
		List<String> result = new ArrayList<>();
		int depth = 0;
		int start = 0;
		char quote = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (quote != 0) {
				if (c == quote) {
					if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
						i++;
					} else {
						quote = 0;
					}
				}
			} else if (c == '"' || c == '\'') {
				quote = c;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
			} else if (c == ',' && depth == 0) {
				result.add(text.substring(start, i).trim());
				start = i + 1;
			}
		}
		String last = text.substring(start).trim();
		if (!last.isEmpty()) {
			result.add(last);
		}
		return result;
	}
}
