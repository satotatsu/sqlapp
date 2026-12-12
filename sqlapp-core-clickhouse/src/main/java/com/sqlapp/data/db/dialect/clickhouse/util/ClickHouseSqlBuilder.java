/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.util.AbstractSqlBuilder;

/** ClickHouse column syntax, retaining native type expressions. */
public class ClickHouseSqlBuilder extends AbstractSqlBuilder<ClickHouseSqlBuilder> {
	private static final long serialVersionUID = 1L;

	public ClickHouseSqlBuilder(Dialect dialect) {
		super(dialect);
	}

	@Override
	public ClickHouseSqlBuilder sqlChar(final String value) {
		return value == null ? this : _add(getDialect().toStringLiteral(value));
	}

	@Override
	protected ClickHouseSqlBuilder typeDefinition(final Column column) {
		String nativeType = column.getDataTypeName();
		if (column.getTypeStructure() != null) {
			if (nativeType == null || nativeType.isBlank())
				nativeType = ClickHouseTypeStructures.render(column.getTypeStructure());
			else if (!ClickHouseTypeStructures.parse(nativeType).equals(column.getTypeStructure()))
				throw new IllegalArgumentException("dataTypeName conflicts with typeStructure: " + column.getName());
			var mapped = new Column();
			getDialect().setDbType(nativeType, null, null, mapped);
			if ((column.getDataType() != com.sqlapp.data.db.datatype.DataType.OTHER
					&& column.getDataType() != mapped.getDataType()) || column.getArrayDimension() != 0)
				throw new IllegalArgumentException(
						"typeStructure conflicts with dataType/arrayDimension: " + column.getName());
		}
		if (nativeType != null && !nativeType.isBlank()) {
			ClickHouseTypes.validate(nativeType);
			boolean nullable = ClickHouseTypes.nullable(nativeType);
			if (nullable != !column.isNotNull()) {
				if (nullable)
					throw new IllegalArgumentException(
							"Nullable type disagrees with nullable=false: " + column.getName());
				if (ClickHouseTypes.cannotBeNullable(nativeType))
					throw new IllegalArgumentException(
							"ClickHouse cannot wrap this type in Nullable; use nullable=false: " + nativeType);
				if (nativeType.startsWith("LowCardinality("))
					nativeType = "LowCardinality(Nullable(" + nativeType.substring(15, nativeType.length() - 1) + "))";
				else
					nativeType = "Nullable(" + nativeType + ")";
			}
			return _add(nativeType);
		}
		if (column.getArrayDimension() > 0)
			throw new IllegalArgumentException(
					"Specify the native ClickHouse Array type expression: " + column.getName());
		if (getDialect().getDbDataType(column) == null
				|| column.getDataType() == com.sqlapp.data.db.datatype.DataType.OTHER)
			throw new IllegalArgumentException("No ClickHouse type mapping for " + column.getDataType()
					+ "; supply a native type expression for " + column.getName());
		if (!column.isNotNull())
			_add("Nullable(");
		super.typeDefinition(column);
		if (!column.isNotNull())
			_add(")");
		return this;
	}

	@Override
	public ClickHouseSqlBuilder definition(final Column column, final boolean remarks) {
		if (column.isIdentity() || column.getOnUpdate() != null || column.getCollation() != null
				|| column.getCharacterSet() != null || column.getCheck() != null)
			throw new IllegalArgumentException(
					"Unsupported ClickHouse column options (identity/onUpdate/collation/characterSet/check): "
							+ column.getName());
		typeDefinition(column);
		if (column.getFormula() != null && !column.getFormula().isBlank()) {
			if (column.getDefaultValue() != null)
				throw new IllegalArgumentException("Formula and default are mutually exclusive: " + column.getName());
			String kind = column.getSpecifics().getOrDefault("clickhouse.default_kind", "MATERIALIZED");
			if (!kind.equals("ALIAS") && !kind.equals("MATERIALIZED"))
				throw new IllegalArgumentException("Invalid ClickHouse formula kind: " + kind);
			space()._add(kind).space()._add(column.getFormula());
		} else if (column.getDefaultValue() != null) {
			space()._add("DEFAULT ")._add(column.getDefaultValue());
		}
		if (remarks && column.getRemarks() != null)
			space()._add("COMMENT ").sqlChar(column.getRemarks());
		String codec = column.getSpecifics().get("clickhouse.compression_codec");
		if (codec != null && !codec.isBlank()) {
			space();
			if (codec.startsWith("CODEC("))
				_add(codec);
			else
				_add("CODEC(")._add(codec)._add(")");
		}
		return this;
	}
}
