/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.util.AbstractSqlBuilder;

public class DatabricksSqlBuilder extends AbstractSqlBuilder<DatabricksSqlBuilder> {
	private static final long serialVersionUID = 1L;

	public DatabricksSqlBuilder(Dialect dialect) {
		super(dialect);
	}

	@Override
	public DatabricksSqlBuilder sqlChar(String value) {
		return value == null ? this : _add(getDialect().toStringLiteral(value));
	}

	@Override
	public DatabricksSqlBuilder name(com.sqlapp.data.schemas.AbstractSchemaObject<?> object, boolean withSchemaName) {
		return appendElement(withSchemaName
				? getDialect().getObjectFullName(object.getCatalogName(), object.getSchemaName(), object.getName())
				: getDialect().quote(object.getName()));
	}

	@Override
	public DatabricksSqlBuilder name(com.sqlapp.data.schemas.Schema schema) {
		return appendElement(getDialect().getObjectFullName(schema.getCatalogName(), schema.getName()));
	}

	@Override
	protected DatabricksSqlBuilder typeDefinition(Column column) {
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.GEOMETRY
				|| column.getDataType() == com.sqlapp.data.db.datatype.DataType.GEOGRAPHY) {
			if (!((com.sqlapp.data.db.dialect.databricks.Databricks) getDialect()).supportsSpatial())
				throw new UnsupportedOperationException(
						"Spatial types require Runtime 17.1+ or a compatible non-Classic SQL Warehouse");
			return _add(DatabricksSpatialHandler.definition(column));
		}
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.TIME) {
			if (!((com.sqlapp.data.db.dialect.databricks.Databricks) getDialect()).supportsTime())
				throw new UnsupportedOperationException("TIME requires a verified modern Databricks profile");
			DatabricksTimeHandler.precision(column);
		}
		if (column.getTypeStructure() != null) {
			if (column.getDomain() != null)
				throw new IllegalArgumentException("Anonymous type cannot reference a domain");
			if (column.getDataType() != com.sqlapp.data.db.datatype.DataType.OTHER)
				throw new IllegalArgumentException(
						"typeStructure requires OTHER dataType for Databricks: " + column.getName());
			String rendered = DatabricksTypes.render(column.getTypeStructure());
			DatabricksTypes.validate(rendered, getDialect());
			if (column.getDataTypeName() != null
					&& !DatabricksTypes.equivalent(column.getDataTypeName(), column.getTypeStructure()))
				throw new IllegalArgumentException("dataTypeName conflicts with typeStructure: " + column.getName());
			return _add(column.getDataTypeName() == null ? rendered : column.getDataTypeName());
		}
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.OTHER) {
			DatabricksTypes.validate(column.getDataTypeName(), getDialect());
			return _add(column.getDataTypeName());
		}
		if (column.getArrayDimension() > 0)
			throw new IllegalArgumentException("Supply a native ARRAY type expression");
		if (getDialect().getDbDataType(column) == null)
			throw new IllegalArgumentException("No Databricks type mapping for " + column.getDataType());
		if (getDialect().getDbDataType(column).getJdbcTypeHandler() instanceof DatabricksIntervalHandler interval)
			interval.validateIntervalColumn(column);
		if ((column.getDataType() == com.sqlapp.data.db.datatype.DataType.DECIMAL
				|| column.getDataType() == com.sqlapp.data.db.datatype.DataType.NUMERIC)
				&& (column.getLength() != null && (column.getLength() < 1 || column.getLength() > 38)
						|| column.getScale() != null && (column.getScale() < 0
								|| column.getScale() > (column.getLength() == null ? 10 : column.getLength()))))
			throw new IllegalArgumentException(
					"Databricks DECIMAL requires 1 <= precision <= 38 and 0 <= scale <= precision");
		return super.typeDefinition(column);
	}

	@Override
	public DatabricksSqlBuilder typeDefinition(com.sqlapp.data.db.datatype.DataType type, String name, Number length,
			Integer scale) {
		Column column = new Column().setDialect(getDialect()).setDataType(type).setDataTypeName(name).setLength(length)
				.setScale(scale);
		return typeDefinition(column);
	}

	@Override
	public DatabricksSqlBuilder definition(Column column, boolean remarks) {
		if (column.getOnUpdate() != null || column.getCollation() != null || column.getCharacterSet() != null
				|| column.getCheck() != null)
			throw new UnsupportedOperationException("Unsupported Databricks column options: " + column.getName());
		if (column.isIdentity() && (column.getDataType() != com.sqlapp.data.db.datatype.DataType.BIGINT
				|| column.getFormula() != null || column.getDefaultValue() != null))
			throw new IllegalArgumentException("Databricks identity requires BIGINT without formula/default");
		if (column.getFormula() != null && column.getDefaultValue() != null)
			throw new IllegalArgumentException("Formula and default are mutually exclusive");
		typeDefinition(column);
		if (column.isNotNull())
			_add(" NOT NULL");
		if (column.isIdentity()) {
			_add(column.getIdentityGenerationType() == com.sqlapp.data.schemas.IdentityGenerationType.ByDefault
					? " GENERATED BY DEFAULT AS IDENTITY"
					: " GENERATED ALWAYS AS IDENTITY");
			long step = column.getIdentityStep() == null ? 1 : column.getIdentityStep();
			if (step == 0)
				throw new IllegalArgumentException("Identity step must not be zero");
			_add(" (START WITH ")
					._add(String.valueOf(column.getIdentityStartValue() == null ? 1 : column.getIdentityStartValue()))
					._add(" INCREMENT BY ")._add(String.valueOf(step))._add(")");
		}
		if (column.getFormula() != null)
			_add(" GENERATED ALWAYS AS (")._add(column.getFormula())._add(")");
		if (column.getDefaultValue() != null)
			_add(" DEFAULT ")._add(column.getDefaultValue());
		if (remarks && column.getRemarks() != null)
			_add(" COMMENT ").sqlChar(column.getRemarks());
		return this;
	}
}
