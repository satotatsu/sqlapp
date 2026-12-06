package com.sqlapp.data.db.dialect.duckdb.util;

import com.sqlapp.data.schemas.TypeStructure;

/** Maps native nested types to common anonymous type metadata. */
public final class DuckDbTypeStructures {
	private DuckDbTypeStructures() {
	}

	public static TypeStructure parse(String type) {
		if (type == null || type.isBlank())
			throw new IllegalArgumentException("DuckDB type is required");
		return DuckDbTaggedJsonCodec.structure(type);
	}

	public static String render(TypeStructure type) {
		return switch (type.kind()) {
		case SCALAR -> scalar(type.scalarName());
		case LIST -> render(type.elementType()) + "[]";
		case ARRAY -> render(type.elementType()) + "[" + type.cardinality() + "]";
		case MAP -> "MAP(" + render(type.keyType()) + ", " + render(type.valueType()) + ")";
		case STRUCT, UNION -> type.kind() + "(" + type.fields().stream().map(f -> {
			if (f.nullable() != null)
				throw new UnsupportedOperationException("DuckDB nested fields do not support explicit nullability");
			return "\"" + f.name().replace("\"", "\"\"") + "\" " + render(f.type());
		}).collect(java.util.stream.Collectors.joining(", ")) + ")";
		};
	}

	static void validateColumnType(com.sqlapp.data.schemas.Column column, com.sqlapp.data.db.dialect.Dialect dialect) {
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.OTHER)
			return;
		TypeStructure structure = column.getTypeStructure();
		// The metadata reader deliberately uses the exact INTERVAL handler for
		// variable-length arrays, with dimensions stored in the legacy model.
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.INTERVAL && column.getArrayDimension() > 0) {
			TypeStructure element = structure;
			int dimensions = 0;
			while (element.kind() == TypeStructure.Kind.LIST) {
				dimensions++;
				element = element.elementType();
			}
			if (dimensions == column.getArrayDimension() && element.kind() == TypeStructure.Kind.SCALAR
					&& "INTERVAL".equalsIgnoreCase(element.scalarName()))
				return;
		}
		var mapped = new com.sqlapp.data.schemas.Column();
		String nativeType = column.getDataTypeName() == null ? render(structure) : column.getDataTypeName();
		if (!dialect.setDbType(nativeType, null, null, mapped) || mapped.getDataType() != column.getDataType()
				|| mapped.getArrayDimension() != column.getArrayDimension())
			throw new IllegalArgumentException(
					"typeStructure conflicts with dataType/arrayDimension: " + column.getName());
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
