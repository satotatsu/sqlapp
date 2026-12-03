/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import java.util.ArrayList;
import com.sqlapp.data.schemas.TypeStructure;

/**
 * Lossless structural metadata for Array, Map and named Tuple; other native
 * types remain scalar leaves.
 */
public final class ClickHouseTypeStructures {
	private ClickHouseTypeStructures() {
	}

	public static TypeStructure parse(String nativeType) {
		ClickHouseTypes.validate(nativeType);
		return parse(nativeType.strip(), 0);
	}

	private static TypeStructure parse(String type, int depth) {
		if (depth > 128)
			throw new IllegalArgumentException("ClickHouse type nesting exceeds 128");
		if (type.startsWith("Array(")) {
			var args = ClickHouseLiterals.arguments(type);
			if (args.size() != 1)
				throw new IllegalArgumentException("Array requires one element type");
			return TypeStructure.list(parse(args.getFirst(), depth + 1));
		}
		if (type.startsWith("Map(")) {
			var args = ClickHouseLiterals.arguments(type);
			if (args.size() != 2)
				throw new IllegalArgumentException("Map requires key and value types");
			return TypeStructure.map(parse(args.getFirst(), depth + 1), parse(args.get(1), depth + 1));
		}
		if (type.startsWith("Tuple(")) {
			var args = ClickHouseLiterals.arguments(type);
			var fields = new ArrayList<TypeStructure.Field>();
			for (String arg : args) {
				int end = ClickHouseLiterals.fieldSeparator(arg);
				// Positional tuples have no named-field equivalent in the shared model.
				if (end < 0)
					return TypeStructure.scalar(type);
				if (arg.substring(end).strip().startsWith("("))
					return TypeStructure.scalar(type);
				String name = identifier(arg.substring(0, end));
				if (name == null)
					return TypeStructure.scalar(type);
				fields.add(new TypeStructure.Field(name, parse(arg.substring(end).strip(), depth + 1)));
			}
			return TypeStructure.struct(fields);
		}
		ClickHouseTypes.validate(type);
		return TypeStructure.scalar(type);
	}

	private static String identifier(String text) {
		if (text.startsWith("`") || text.startsWith("\"")) {
			char quote = text.charAt(0);
			if (text.length() < 2 || text.charAt(text.length() - 1) != quote)
				throw new IllegalArgumentException("Invalid ClickHouse tuple field identifier");
			String body = text.substring(1, text.length() - 1);
			var result = new StringBuilder();
			for (int i = 0; i < body.length(); i++) {
				char c = body.charAt(i);
				if (c == '\\' && i + 1 < body.length()) {
					char escaped = body.charAt(++i);
					Character decoded = switch (escaped) {
					case 'a' -> '\u0007';
					case 'b' -> '\b';
					case 'e' -> '\u001b';
					case 'f' -> '\f';
					case 'n' -> '\n';
					case 'r' -> '\r';
					case 't' -> '\t';
					case 'v' -> '\u000b';
					case '0' -> '\0';
					case '\\', '\'', '`', '"' -> escaped;
					default -> null;
					};
					if (decoded == null)
						return null; // Keep unmodeled native escapes opaque rather than change an identifier.
					result.append(decoded);
				} else {
					if (c == quote && i + 1 < body.length() && body.charAt(i + 1) == quote)
						i++;
					result.append(c);
				}
			}
			return result.toString();
		}
		if (!text.matches("[\\p{L}_][\\p{L}\\p{N}_]*"))
			return null;
		return text;
	}

	public static String render(TypeStructure type) {
		return render(type, 0);
	}

	private static String render(TypeStructure type, int depth) {
		if (depth > 128)
			throw new IllegalArgumentException("ClickHouse type nesting exceeds 128");
		return switch (type.kind()) {
		case SCALAR -> {
			ClickHouseTypes.validate(type.scalarName());
			yield type.scalarName();
		}
		case LIST -> "Array(" + render(type.elementType(), depth + 1) + ")";
		case MAP -> "Map(" + render(type.keyType(), depth + 1) + ", " + render(type.valueType(), depth + 1) + ")";
		case STRUCT -> {
			var fields = new ArrayList<String>();
			for (var field : type.fields()) {
				if (field.nullable() != null)
					throw new UnsupportedOperationException(
							"Use a native Nullable type leaf for ClickHouse tuple field nullability");
				String name = field.name().replace("\\", "\\\\").replace("`", "\\`").replace("\n", "\\n")
						.replace("\r", "\\r").replace("\t", "\\t").replace("\0", "\\0");
				fields.add("`" + name + "` " + render(field.type(), depth + 1));
			}
			yield "Tuple(" + String.join(", ", fields) + ")";
		}
		case ARRAY, UNION -> throw new UnsupportedOperationException(
				"ClickHouse has no direct fixed-array or named-union TypeStructure mapping; use an exact native type");
		};
	}
}
