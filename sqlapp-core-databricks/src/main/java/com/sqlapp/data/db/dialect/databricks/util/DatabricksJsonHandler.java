/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.io.Serializable;
import java.sql.*;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/**
 * Canonical JSON preserves nested nulls and six-digit timestamp fractions in
 * UTC.
 */
public final class DatabricksJsonHandler implements JdbcTypeHandler, Serializable {
	private static final long serialVersionUID = 1L;
	private static final String OPTIONS = "map('mode','FAILFAST','ignoreNullFields','false','timeZone','UTC','timestampFormat',"
			+ literal("yyyy-MM-dd'T'HH:mm:ss.SSSSSSXXX") + ",'timestampNTZFormat',"
			+ literal("yyyy-MM-dd'T'HH:mm:ss.SSSSSS") + ")";

	@Override
	public boolean supportsOtherJdbcBinding() {
		return true;
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return rs.getString(index);
	}

	@Override
	public Object getObject(ResultSet rs, String name) throws SQLException {
		return rs.getString(name);
	}

	@Override
	public Object getObject(ResultSet rs, int index, Column column) throws SQLException {
		var limits = DatabricksVariantLimits.from(column);
		String value = rs.getString(index);
		if (scalarVariant(column))
			return DatabricksVariantScalar.prepare(value, limits);
		var type = DatabricksTypes.structure(column.getDataTypeName());
		if (value != null && DatabricksTypes.containsVariant(type)) {
			validate(column);
			return DatabricksNestedTime.prepareRead(value, type, limits);
		}
		return DatabricksNestedTime.requiresConversion(type) ? prepareValue(value, column) : value;
	}

	@Override
	public void setObject(PreparedStatement st, int index, Object value) throws SQLException {
		if (value == null)
			st.setNull(index, Types.VARCHAR);
		else if (value instanceof String text)
			st.setString(index, text);
		else
			throw new SQLException("Databricks nested values require canonical JSON text");
	}

	@Override
	public String readExpression(String expression, Column c) {
		var limits = DatabricksVariantLimits.from(c);
		if (scalarVariant(c))
			return DatabricksVariantScalar.read(expression, limits);
		validate(c);
		return "to_json("
				+ DatabricksNestedTime.convert(expression, DatabricksTypes.structure(c.getDataTypeName()), true, limits)
				+ ", " + options(c) + ")";
	}

	@Override
	public String writeExpression(String expression, Column c) {
		var limits = DatabricksVariantLimits.from(c);
		if (scalarVariant(c))
			return DatabricksVariantScalar.write(expression, limits);
		validate(c);
		var type = DatabricksTypes.structure(c.getDataTypeName());
		String schema = DatabricksNestedTime.requiresConversion(type)
				? DatabricksTypes.render(DatabricksNestedTime.jsonType(type))
				: c.getDataTypeName();
		return DatabricksNestedTime.convert(
				"from_json(" + expression + ", " + literal(schema) + ", " + options(c) + ")", type, false, limits);
	}

	/** Whether JSON transport requires higher-order map key conversion. */
	public static boolean requiresMapKeyConversion(Column column) {
		return DatabricksTypes.json(column.getDataTypeName())
				&& DatabricksNestedTime.hasConvertedMapKey(DatabricksTypes.structure(column.getDataTypeName()));
	}

	/** Whether the JSON bridge requires native key or leaf conversion. */
	public static boolean requiresJsonConversion(Column column) {
		return scalarVariant(column) || DatabricksTypes.json(column.getDataTypeName())
				&& DatabricksNestedTime.requiresConversion(DatabricksTypes.structure(column.getDataTypeName()));
	}

	/**
	 * JSON parser schema, with converted keys and leaves represented as strings.
	 */
	public static String jsonSchema(Column column) {
		if (scalarVariant(column))
			return DatabricksVariantScalar.SCHEMA;
		return DatabricksTypes
				.render(DatabricksNestedTime.jsonType(DatabricksTypes.structure(column.getDataTypeName())));
	}

	/** Converts a parsed JSON value back to the declared native map key types. */
	public static String restoreMapKeys(String expression, Column column) {
		return restoreJsonTypes(expression, column);
	}

	/**
	 * Restores native temporal keys and exact INTERVAL/spatial leaves from the JSON
	 * bridge.
	 */
	public static String restoreJsonTypes(String expression, Column column) {
		var limits = DatabricksVariantLimits.from(column);
		if (scalarVariant(column))
			return DatabricksVariantScalar.restore(expression, limits);
		validate(column);
		return DatabricksNestedTime.convert(expression, DatabricksTypes.structure(column.getDataTypeName()), false,
				limits);
	}

	private static String options(Column c) {
		return DatabricksTypes.containsTime(DatabricksTypes.structure(c.getDataTypeName()))
				? OPTIONS.substring(0, OPTIONS.length() - 1) + ",'timeFormat','HH:mm:ss.SSSSSS')"
				: OPTIONS;
	}

	public static String prepareValue(Object value, Column column) {
		var limits = DatabricksVariantLimits.from(column);
		if (scalarVariant(column))
			return DatabricksVariantScalar.prepare(value, limits);
		validate(column);
		if (value == null)
			return null;
		if (!(value instanceof String text))
			throw new IllegalArgumentException("Databricks nested values require canonical JSON text");
		var type = DatabricksTypes.structure(column.getDataTypeName());
		return DatabricksTypes.containsTime(type) || DatabricksNestedTime.requiresConversion(type)
				? DatabricksNestedTime.prepare(text, type, limits)
				: text;
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value, Column column) throws SQLException {
		setObject(statement, index, prepareValue(value, column));
	}

	public static String literal(String text) {
		return "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'";
	}

	private static void validate(Column c) {
		DatabricksTypes.validate(c.getDataTypeName());
		if (!DatabricksTypes.json(c.getDataTypeName()))
			throw new IllegalArgumentException("No JSON codec for " + c.getDataTypeName());
		DatabricksNestedTime.validateSchema(DatabricksTypes.structure(c.getDataTypeName()));
	}

	private static boolean scalarVariant(Column column) {
		return "VARIANT".equalsIgnoreCase(column.getDataTypeName() == null ? null : column.getDataTypeName().strip());
	}
}
