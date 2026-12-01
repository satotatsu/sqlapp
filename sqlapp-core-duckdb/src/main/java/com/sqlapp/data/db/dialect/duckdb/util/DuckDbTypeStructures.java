package com.sqlapp.data.db.dialect.duckdb.util;

import com.sqlapp.data.schemas.TypeStructure;

/** Maps native nested types to common anonymous type metadata. */
public final class DuckDbTypeStructures {
	private DuckDbTypeStructures() { }

	public static TypeStructure parse(String type) {
		if (type == null || type.isBlank()) throw new IllegalArgumentException("DuckDB type is required");
		return DuckDbTaggedJsonCodec.structure(type);
	}

	public static String render(TypeStructure type) {
		return switch (type.kind()) {
			case SCALAR -> scalar(type.scalarName());
			case LIST -> render(type.elementType()) + "[]";
			case ARRAY -> render(type.elementType()) + "[" + type.cardinality() + "]";
			case MAP -> "MAP(" + render(type.keyType()) + ", " + render(type.valueType()) + ")";
			case STRUCT, UNION -> type.kind() + "(" + type.fields().stream().map(f -> {
				if (f.nullable() != null) throw new UnsupportedOperationException("DuckDB nested fields do not support explicit nullability");
				return "\"" + f.name().replace("\"", "\"\"") + "\" " + render(f.type());
			}).collect(java.util.stream.Collectors.joining(", ")) + ")";
		};
	}

	private static String scalar(String name) {
		// Unknown native types remain readable. Generation accepts identifier/type
		// parameters only; unsupported expressions require the original native DDL.
		if (!name.matches("[A-Za-z_][A-Za-z_0-9]*(?: [A-Za-z_][A-Za-z_0-9]*)*(?:\\([0-9]+(?:\\s*,\\s*[0-9]+)?\\))?")
				&& !name.matches("\"(?:[^\"]|\"\")+\""))
			throw new IllegalArgumentException("Unsupported DuckDB scalar type expression: " + name);
		return name;
	}
}
