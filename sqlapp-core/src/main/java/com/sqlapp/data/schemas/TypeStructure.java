package com.sqlapp.data.schemas;

import java.io.Serializable;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Immutable anonymous column type structure, independent of named schema Types.
 * Scalar names retain native spelling. The compact XML notation uses
 * LIST&lt;T&gt;, ARRAY&lt;T,n&gt;, MAP&lt;K,V&gt;, STRUCT&lt;"field":T&gt; and
 * UNION. This notation describes metadata; it is not executable SQL.
 */
public record TypeStructure(Kind kind, String scalarName, List<Field> fields, List<TypeStructure> arguments,
		Integer cardinality) implements Serializable {
	private static final long serialVersionUID = 1L;

	public enum Kind {
		SCALAR, LIST, ARRAY, MAP, STRUCT, UNION
	}

	public record Field(String name, TypeStructure type, Boolean nullable) implements Serializable {
		public Field {
			Objects.requireNonNull(name, "field name");
			Objects.requireNonNull(type, "field type");
		}

		public Field(String name, TypeStructure type) {
			this(name, type, null);
		}
	}

	public TypeStructure {
		Objects.requireNonNull(kind, "type kind");
		fields = List.copyOf(fields);
		arguments = List.copyOf(arguments);
		if (kind == Kind.SCALAR) {
			if (scalarName == null || scalarName.isBlank())
				throw new IllegalArgumentException("Scalar type requires a name");
		} else if (scalarName != null)
			throw new IllegalArgumentException("Only scalar types have scalar names");
		int count = switch (kind) {
		case LIST, ARRAY -> 1;
		case MAP -> 2;
		default -> 0;
		};
		if (arguments.size() != count)
			throw new IllegalArgumentException("Invalid type argument count for " + kind);
		if (kind != Kind.STRUCT && kind != Kind.UNION && !fields.isEmpty())
			throw new IllegalArgumentException("Only STRUCT/UNION have fields");
		if (kind == Kind.UNION && fields.isEmpty())
			throw new IllegalArgumentException("UNION requires alternatives");
		if (fields.stream().map(Field::name).distinct().count() != fields.size())
			throw new IllegalArgumentException("Duplicate type field names");
		if (kind == Kind.ARRAY ? cardinality == null || cardinality <= 0 : cardinality != null)
			throw new IllegalArgumentException("Only fixed ARRAY requires a positive cardinality");
	}

	public static TypeStructure scalar(String name) {
		return new TypeStructure(Kind.SCALAR, name, List.of(), List.of(), null);
	}

	public static TypeStructure list(TypeStructure element) {
		return new TypeStructure(Kind.LIST, null, List.of(), List.of(element), null);
	}

	public static TypeStructure array(TypeStructure element, int size) {
		return new TypeStructure(Kind.ARRAY, null, List.of(), List.of(element), size);
	}

	public static TypeStructure map(TypeStructure key, TypeStructure value) {
		return new TypeStructure(Kind.MAP, null, List.of(), List.of(key, value), null);
	}

	public static TypeStructure struct(List<Field> fields) {
		return new TypeStructure(Kind.STRUCT, null, fields, List.of(), null);
	}

	public static TypeStructure union(List<Field> fields) {
		return new TypeStructure(Kind.UNION, null, fields, List.of(), null);
	}

	public TypeStructure elementType() {
		if (kind != Kind.ARRAY && kind != Kind.LIST)
			throw new IllegalStateException("Not an array/list");
		return arguments.getFirst();
	}

	public TypeStructure keyType() {
		if (kind != Kind.MAP)
			throw new IllegalStateException("Not a map");
		return arguments.getFirst();
	}

	public TypeStructure valueType() {
		if (kind != Kind.MAP)
			throw new IllegalStateException("Not a map");
		return arguments.get(1);
	}

	private static String quote(String text) {
		return "\"" + text.replace("\"", "\"\"") + "\"";
	}

	@Override
	public String toString() {
		return switch (kind) {
		case SCALAR -> quote(scalarName);
		case LIST -> "LIST<" + elementType() + ">";
		case ARRAY -> "ARRAY<" + elementType() + "," + cardinality + ">";
		case MAP -> "MAP<" + keyType() + "," + valueType() + ">";
		case STRUCT,
				UNION ->
			kind + "<"
					+ fields.stream()
							.map(f -> quote(f.name()) + ":" + f.type()
									+ (f.nullable() == null ? "" : f.nullable() ? " NULL" : " NOT NULL"))
							.collect(Collectors.joining(","))
					+ ">";
		};
	}

	/** Reads the compact metadata notation emitted by toString(). */
	public static TypeStructure parse(String text) {
		Parser p = new Parser(Objects.requireNonNull(text));
		TypeStructure type = p.type(0);
		p.space();
		if (p.pos != text.length())
			throw p.error();
		return type;
	}

	private static final class Parser {
		final String text;
		int pos;

		Parser(String text) {
			this.text = text;
		}

		IllegalArgumentException error() {
			return new IllegalArgumentException("Invalid type structure at " + pos);
		}

		void space() {
			while (pos < text.length() && Character.isWhitespace(text.charAt(pos)))
				pos++;
		}

		boolean take(String token) {
			space();
			if (text.startsWith(token, pos)) {
				pos += token.length();
				return true;
			}
			return false;
		}

		void need(String token) {
			if (!take(token))
				throw error();
		}

		String quoted() {
			need("\"");
			StringBuilder result = new StringBuilder();
			while (pos < text.length()) {
				char ch = text.charAt(pos++);
				if (ch == '"') {
					if (pos < text.length() && text.charAt(pos) == '"') {
						pos++;
						result.append(ch);
					} else
						return result.toString();
				} else
					result.append(ch);
			}
			throw error();
		}

		TypeStructure type(int depth) {
			if (depth > 128)
				throw new IllegalArgumentException("Type nesting exceeds 128");
			space();
			if (pos < text.length() && text.charAt(pos) == '"')
				return scalar(quoted());
			int start = pos;
			while (pos < text.length() && Character.isLetter(text.charAt(pos)))
				pos++;
			Kind kind;
			try {
				kind = Kind.valueOf(text.substring(start, pos));
			} catch (IllegalArgumentException e) {
				throw error();
			}
			need("<");
			TypeStructure result;
			if (kind == Kind.STRUCT || kind == Kind.UNION) {
				var fields = new java.util.ArrayList<Field>();
				if (!take(">")) {
					do {
						String name = quoted();
						need(":");
						TypeStructure child = type(depth + 1);
						Boolean nullable = take("NOT NULL") ? Boolean.FALSE : take("NULL") ? Boolean.TRUE : null;
						fields.add(new Field(name, child, nullable));
					} while (take(","));
					need(">");
				}
				return kind == Kind.STRUCT ? struct(fields) : union(fields);
			}
			TypeStructure first = type(depth + 1);
			if (kind == Kind.LIST)
				result = list(first);
			else if (kind == Kind.MAP) {
				need(",");
				result = map(first, type(depth + 1));
			} else if (kind == Kind.ARRAY) {
				need(",");
				space();
				start = pos;
				while (pos < text.length() && Character.isDigit(text.charAt(pos)))
					pos++;
				try {
					result = array(first, Integer.parseInt(text.substring(start, pos)));
				} catch (NumberFormatException e) {
					throw error();
				}
			} else
				throw error();
			need(">");
			return result;
		}
	}
}
