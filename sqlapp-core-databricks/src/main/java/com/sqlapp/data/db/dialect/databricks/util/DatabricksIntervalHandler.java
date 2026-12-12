/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.io.Serializable;
import java.math.BigInteger;
import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.datatype.*;
import com.sqlapp.data.interval.IntervalValue;
import com.sqlapp.data.schemas.Column;

/**
 * Exact standard interval text transport with Databricks
 * int32-month/int64-microsecond bounds.
 */
public final class DatabricksIntervalHandler implements IntervalTypeHandler, Serializable {
	private static final long serialVersionUID = 1L;
	private final DataType type;

	public DatabricksIntervalHandler(DataType type) {
		this.type = Objects.requireNonNull(type, "type");
		new StandardIntervalCodec(type, 18, 6);
	}

	public static DataType type(String declaration) {
		if (declaration == null)
			return null;
		String name = declaration.strip().toUpperCase(Locale.ROOT).replaceAll("\\s+", "_");
		try {
			DataType candidate = DataType.valueOf(name);
			new StandardIntervalCodec(candidate, 18, 6);
			return candidate;
		} catch (IllegalArgumentException unsupported) {
			return null;
		}
	}

	private StandardIntervalCodec codec(Column column) {
		if (column != null)
			validateIntervalColumn(column);
		return new StandardIntervalCodec(type, 18, 6);
	}

	@Override
	public void validateIntervalColumn(Column column) {
		if (column.getArrayDimension() != 0 || column.getDataType() != type)
			throw new IllegalArgumentException("Databricks intervals require a scalar matching qualifier");
		if (column.getLength() != null && column.getLength() != 18L
				|| column.getScale() != null && column.getScale() != (type.name().endsWith("SECOND") ? 6 : 0))
			throw new IllegalArgumentException(
					"Databricks interval precision is fixed; omit length/scale or adapt the interval column");
	}

	private StandardIntervalCodec.Result checked(Object input, Column column) {
		var result = codec(column).convert(input);
		IntervalValue value = result.value();
		if (type == DataType.INTERVAL_YEAR || type == DataType.INTERVAL_MONTH
				|| type == DataType.INTERVAL_YEAR_TO_MONTH)
			Math.toIntExact(value.months());
		else
			BigInteger.valueOf(value.timePart().getSeconds()).multiply(BigInteger.valueOf(1_000_000))
					.add(BigInteger.valueOf(value.timePart().getNano() / 1000)).longValueExact();
		return result;
	}

	@Override
	public IntervalConversion prepareInterval(Object value, Column column) {
		var result = checked(value, column);
		return new IntervalConversion(result.value(), result.warnings().stream().map(Enum::name).toList());
	}

	@Override
	public IntervalPrecision intervalPrecision(Column column) {
		validateIntervalColumn(column);
		return new IntervalPrecision(-1, type.name().endsWith("SECOND") ? 6 : 0);
	}

	@Override
	public Column adaptIntervalColumn(Column column, IntervalPrecision precision) {
		return column.setLength(null).setScale(null).setDataTypeName(null);
	}

	public String literal(Object value, Column column) {
		if (value == null)
			return "NULL";
		return "INTERVAL '" + checked(value, column).text() + "' " + qualifier();
	}

	@Override
	public Object getObject(ResultSet rows, int index) throws SQLException {
		String text = rows.getString(index);
		return text == null ? null : checked(text, null).value();
	}

	@Override
	public Object getObject(ResultSet rows, String label) throws SQLException {
		String text = rows.getString(label);
		return text == null ? null : checked(text, null).value();
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value) throws SQLException {
		setObject(statement, index, value, null);
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value, Column column) throws SQLException {
		if (value == null)
			statement.setNull(index, Types.VARCHAR);
		else {
			IntervalValue canonical = checked(value, column).value();
			statement.setString(index, yearMonth() ? Long.toString(canonical.months())
					: new StandardIntervalCodec(DataType.INTERVAL_DAY_TO_SECOND, 18, 6).convert(canonical).text());
		}
	}

	@Override
	public String readExpression(String quotedColumn, Column column) {
		validateIntervalColumn(column);
		return "CAST(" + quotedColumn + " AS STRING)";
	}

	@Override
	public String writeExpression(String expression, Column column) {
		validateIntervalColumn(column);
		// Warehouse 2026.46 loses the sign when casting '-0.000001' directly to SECOND.
		// Parse a wide family representation first, then resize the already typed
		// interval.
		String base = yearMonth() ? "MONTH" : "DAY TO SECOND";
		String cast = "CAST(" + expression + " AS INTERVAL " + base + ")";
		return base.equals(qualifier()) ? cast : "CAST(" + cast + " AS INTERVAL " + qualifier() + ")";
	}

	private boolean yearMonth() {
		return type == DataType.INTERVAL_YEAR || type == DataType.INTERVAL_MONTH
				|| type == DataType.INTERVAL_YEAR_TO_MONTH;
	}

	private String qualifier() {
		return type.name().substring("INTERVAL_".length()).replace('_', ' ');
	}
}
