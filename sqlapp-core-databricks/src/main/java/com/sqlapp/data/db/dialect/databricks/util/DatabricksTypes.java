/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.util.Locale;
import com.sqlapp.data.schemas.TypeStructure;
import java.util.List;
import java.util.ArrayList;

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
		return t.matches("(?s)(?:ARRAY|MAP|STRUCT)\\s*<.*");
	}

	public static void validate(String type) {
		structure(type);
	}

	public static TypeStructure structure(String type) {
		var p = new Parser(type);
		TypeStructure result = p.type();
		p.ws();
		if (p.i != p.s.length())
			throw p.bad();
		return result;
	}

	/** Generates a validated native expression from anonymous type metadata. */
	public static String render(TypeStructure type) {
		String result = switch (type.kind()) {
		case SCALAR -> type.scalarName();
		case LIST -> "ARRAY<" + render(type.elementType()) + ">";
		case MAP -> "MAP<" + render(type.keyType()) + "," + render(type.valueType()) + ">";
		case STRUCT -> "STRUCT<" + type.fields().stream()
				.map(f -> "`" + f.name().replace("`", "``") + "`:" + render(f.type())
						+ (Boolean.FALSE.equals(f.nullable()) ? " NOT NULL" : ""))
				.collect(java.util.stream.Collectors.joining(",")) + ">";
		case ARRAY, UNION -> throw new UnsupportedOperationException("Databricks does not support " + type.kind());
		};
		validate(result);
		return result;
	}

	private static final class Parser {
		final String s;
		int i;
		int depth;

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

		String field() {
			ws();
			int start = i;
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
				return s.substring(start + 1, i - 1).replace("``", "`");
			} else {
				word();
				return s.substring(start, i);
			}
		}

		TypeStructure type() {
			if (++depth > 128)
				throw bad();
			ws();
			int start = i;
			String t = word();
			TypeStructure result = null;
			switch (t) {
			case "ARRAY" -> {
				need('<');
				result = TypeStructure.list(type());
				need('>');
			}
			case "MAP" -> {
				need('<');
				TypeStructure key = type();
				need(',');
				result = TypeStructure.map(key, type());
				need('>');
			}
			case "STRUCT" -> {
				List<TypeStructure.Field> fields = new ArrayList<>();
				need('<');
				if (!take('>')) {
					do {
						String name = field();
						need(':');
						TypeStructure child = type();
						Boolean nullable = null;
						ws();
						int before = i;
						if (i < s.length() && Character.isLetter(s.charAt(i))) {
							if (!word().equals("NOT") || !word().equals("NULL"))
								throw bad();
							nullable = false;
						} else
							i = before;
						fields.add(new TypeStructure.Field(name, child, nullable));
					} while (take(','));
					need('>');
				}
				result = TypeStructure.struct(fields);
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
			depth--;
			return result == null ? TypeStructure.scalar(s.substring(start, i).strip()) : result;
		}
	}
}
