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

	/** SQL type keywords ignore case/spacing; quoted field identities do not. */
	public static boolean equivalent(String nativeType, TypeStructure model) {
		return canonical(structure(nativeType)).equals(canonical(model));
	}

	private static TypeStructure canonical(TypeStructure type) {
		return switch (type.kind()) {
		case SCALAR -> {
			String name = type.scalarName().replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
			yield TypeStructure.scalar(name.equals("TIME") ? "TIME(6)" : name);
		}
		case LIST -> TypeStructure.list(canonical(type.elementType()));
		case MAP -> TypeStructure.map(canonical(type.keyType()), canonical(type.valueType()));
		case STRUCT -> TypeStructure.struct(type.fields().stream()
				.map(field -> new TypeStructure.Field(field.name(), canonical(field.type()), field.nullable()))
				.toList());
		default -> throw new UnsupportedOperationException("Unsupported Databricks type structure " + type.kind());
		};
	}

	/** Includes nested VARIANT leaves, without mistaking field names for types. */
	public static boolean containsVariant(TypeStructure type) {
		return containsScalar(type, name -> "VARIANT".equalsIgnoreCase(name));
	}

	public static boolean containsTime(TypeStructure type) {
		return containsScalar(type,
				name -> name.stripLeading().toUpperCase(Locale.ROOT).matches("TIME(?:\\s*\\(.*\\))?"));
	}

	/** Includes SQL standard year-month and day-time interval leaves. */
	public static boolean containsInterval(TypeStructure type) {
		return containsScalar(type, name -> DatabricksIntervalHandler.type(name) != null);
	}

	/** Includes fixed-SRID GEOMETRY/GEOGRAPHY leaves. */
	public static boolean containsSpatial(TypeStructure type) {
		return containsScalar(type,
				name -> name.stripLeading().toUpperCase(Locale.ROOT).matches("(?s)(?:GEOMETRY|GEOGRAPHY)\\s*\\(.*\\)"));
	}

	static boolean containsDecimal(TypeStructure type) {
		return containsScalar(type, name -> name.replaceAll("\\s", "").toUpperCase(Locale.ROOT)
				.matches("(?:DECIMAL|NUMERIC)(?:\\(.*\\))?"));
	}

	private static boolean containsScalar(TypeStructure type, java.util.function.Predicate<String> predicate) {
		return switch (type.kind()) {
		case SCALAR -> predicate.test(type.scalarName());
		case LIST -> containsScalar(type.elementType(), predicate);
		case MAP -> containsScalar(type.keyType(), predicate) || containsScalar(type.valueType(), predicate);
		case STRUCT -> type.fields().stream().anyMatch(field -> containsScalar(field.type(), predicate));
		default -> false;
		};
	}

	public static void validate(String type, com.sqlapp.data.db.dialect.Dialect dialect) {
		TypeStructure structure = structure(type);
		if (containsSpatial(structure)
				&& !((com.sqlapp.data.db.dialect.databricks.Databricks) dialect).supportsSpatial())
			throw new UnsupportedOperationException(
					"Nested spatial types require Runtime 17.1+ or SQL Warehouse 2026.46+");
		if (containsTime(structure) && !((com.sqlapp.data.db.dialect.databricks.Databricks) dialect).supportsTime())
			throw new UnsupportedOperationException("Nested TIME requires a verified modern Databricks profile");
		if (containsVariant(structure)
				&& !((com.sqlapp.data.db.dialect.databricks.Databricks) dialect).supportsVariantMetadata())
			throw new UnsupportedOperationException("VARIANT DDL requires Runtime 15.3+ or SQL Warehouse 2026.46+");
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
			case "TIME" -> {
				if (take('(')) {
					ws();
					int precisionStart = i;
					number();
					if (Integer.parseInt(s.substring(precisionStart, i)) > 6)
						throw bad();
					need(')');
				}
			}
			case "GEOMETRY", "GEOGRAPHY" -> {
				need('(');
				number();
				need(')');
				DatabricksSpatialHandler.nestedColumn(s.substring(start, i).strip());
			}
			case "INTERVAL" -> {
				String first = word();
				int afterFirst = i;
				ws();
				if (i < s.length() && Character.isLetter(s.charAt(i))) {
					if (word().equals("TO"))
						word();
					else
						i = afterFirst;
				}
				if (DatabricksIntervalHandler.type(s.substring(start, i).strip()) == null)
					throw bad();
			}
			case "CHAR", "VARCHAR" -> {
				need('(');
				number();
				need(')');
			}
			case "BOOLEAN", "TINYINT", "SMALLINT", "INT", "INTEGER", "BIGINT", "FLOAT", "REAL", "DOUBLE", "STRING",
					"BINARY", "DATE", "TIMESTAMP", "TIMESTAMP_LTZ", "TIMESTAMP_NTZ", "VARIANT" ->
				{
				}
			default -> throw bad();
			}
			depth--;
			return result == null ? TypeStructure.scalar(s.substring(start, i).strip()) : result;
		}
	}
}
