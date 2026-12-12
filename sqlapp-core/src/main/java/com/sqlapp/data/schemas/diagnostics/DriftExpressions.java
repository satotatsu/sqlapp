/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

/**
 * Text comparison of expressions for the drift match check. Only differences
 * that cannot change the meaning are ignored: whitespace outside quoted text
 * and parentheses that enclose the whole expression. Everything else, including
 * letter case, is kept, because the meaning depends on the database.
 */
final class DriftExpressions {

	private DriftExpressions() {
	}

	/** Whether the two texts are the same after the trivial normalization. */
	static boolean sameText(final String left, final String right) {
		return normalize(left).equals(normalize(right));
	}

	static String normalize(final String text) {
		String value = collapse(text);
		while (enclosed(value)) {
			value = value.substring(1, value.length() - 1).strip();
		}
		return value;
	}

	/**
	 * Collapses whitespace outside single or double quotes, and removes it next
	 * to parentheses and commas.
	 */
	private static String collapse(final String text) {
		final StringBuilder builder = new StringBuilder(text.length());
		char quote = 0;
		boolean pendingSpace = false;
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (quote != 0) {
				builder.append(c);
				if (c == quote) {
					quote = 0;
				}
				continue;
			}
			if (Character.isWhitespace(c)) {
				pendingSpace = true;
				continue;
			}
			if (pendingSpace && !builder.isEmpty() && !isTight(c) && !isTight(builder.charAt(builder.length() - 1))) {
				builder.append(' ');
			}
			pendingSpace = false;
			builder.append(c);
			if (c == '\'' || c == '"') {
				quote = c;
			}
		}
		return builder.toString();
	}

	private static boolean isTight(final char c) {
		return c == '(' || c == ')' || c == ',';
	}

	/** Whether the first parenthesis closes at the last character. */
	private static boolean enclosed(final String value) {
		if (value.length() < 2 || value.charAt(0) != '(' || value.charAt(value.length() - 1) != ')') {
			return false;
		}
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < value.length(); i++) {
			final char c = value.charAt(i);
			if (quote != 0) {
				if (c == quote) {
					quote = 0;
				}
				continue;
			}
			if (c == '\'' || c == '"') {
				quote = c;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
				if (depth == 0 && i < value.length() - 1) {
					return false;
				}
			}
		}
		return depth == 0;
	}
}
