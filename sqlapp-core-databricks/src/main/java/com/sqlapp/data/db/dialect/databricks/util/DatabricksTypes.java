/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.util.Locale;

/**
 * Validates native type expressions as types, never arbitrary SQL fragments.
 */
public final class DatabricksTypes {
	private DatabricksTypes() {
	}

	public static boolean json(String type) {
		if (type == null)
			return false;
		String t = type.stripLeading().toUpperCase(Locale.ROOT);
		return t.startsWith("ARRAY<") || t.startsWith("ARRAY <") || t.startsWith("MAP<") || t.startsWith("MAP <")
				|| t.startsWith("STRUCT<") || t.startsWith("STRUCT <");
	}

	public static void validate(String type) {
		var p = new Parser(type);
		p.type();
		p.ws();
		if (p.i != p.s.length())
			throw p.bad();
	}

	private static final class Parser {
		final String s;
		int i;

		Parser(String s) {
			if (s == null || s.isBlank())
				throw new IllegalArgumentException("Databricks native type is required");
			this.s = s;
		}

		IllegalArgumentException bad() {
			return new IllegalArgumentException("Invalid or unsupported Databricks type expression: " + s);
		}

		void ws() {
			while (i < s.length() && Character.isWhitespace(s.charAt(i)))
				i++;
		}

		boolean take(char c) {
			ws();
			if (i < s.length() && s.charAt(i) == c) {
				i++;
				return true;
			}
			return false;
		}

		void need(char c) {
			if (!take(c))
				throw bad();
		}

		String word() {
			ws();
			int a = i;
			while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_'))
				i++;
			if (a == i)
				throw bad();
			return s.substring(a, i).toUpperCase(Locale.ROOT);
		}

		void number() {
			ws();
			int a = i;
			while (i < s.length() && Character.isDigit(s.charAt(i)))
				i++;
			if (a == i)
				throw bad();
		}

		void field() {
			ws();
			if (i < s.length() && s.charAt(i) == '`') {
				i++;
				boolean closed = false;
				while (i < s.length()) {
					if (s.charAt(i++) == '`') {
						if (i < s.length() && s.charAt(i) == '`')
							i++;
						else {
							closed = true;
							break;
						}
					}
				}
				if (!closed)
					throw bad();
			} else
				word();
		}

		void type() {
			String t = word();
			switch (t) {
			case "ARRAY" -> {
				need('<');
				type();
				need('>');
			}
			case "MAP" -> {
				need('<');
				type();
				need(',');
				type();
				need('>');
			}
			case "STRUCT" -> {
				need('<');
				if (!take('>')) {
					do {
						field();
						need(':');
						type();
						ws();
						int before = i;
						if (i < s.length() && Character.isLetter(s.charAt(i))) {
							if (!word().equals("NOT") || !word().equals("NULL"))
								throw bad();
						} else
							i = before;
					} while (take(','));
					need('>');
				}
			}
			case "DECIMAL", "NUMERIC" -> {
				if (take('(')) {
					number();
					if (take(','))
						number();
					need(')');
				}
			}
			case "CHAR", "VARCHAR" -> {
				need('(');
				number();
				need(')');
			}
			case "BOOLEAN", "TINYINT", "SMALLINT", "INT", "INTEGER", "BIGINT", "FLOAT", "REAL", "DOUBLE", "STRING",
					"BINARY", "DATE", "TIMESTAMP", "TIMESTAMP_LTZ", "TIMESTAMP_NTZ" ->
				{
				}
			default -> throw bad();
			}
		}
	}
}
