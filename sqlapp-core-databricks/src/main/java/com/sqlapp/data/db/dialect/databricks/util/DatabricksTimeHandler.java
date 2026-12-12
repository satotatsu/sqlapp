package com.sqlapp.data.db.dialect.databricks.util;

import java.io.Serializable;
import java.sql.*;
import java.time.LocalTime;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/**
 * Text transport avoids JDBC TIME conversions that discard fractional seconds.
 */
public final class DatabricksTimeHandler implements JdbcTypeHandler, Serializable {
	private static final long serialVersionUID = 1L;

	public static int precision(Column column) {
		long precision = column.getLength() == null ? 6 : column.getLength();
		if (precision < 0 || precision > 6 || column.getScale() != null)
			throw new IllegalArgumentException("Databricks TIME requires precision 0..6 in length and no scale");
		return (int) precision;
	}

	public static String encode(Object value, Column column) {
		int precision = precision(column);
		if (value == null)
			return null;
		LocalTime time;
		if (value instanceof LocalTime local)
			time = local;
		else if (value instanceof java.sql.Time sql) {
			if (Math.floorMod(sql.getTime(), 1000) != 0)
				throw new IllegalArgumentException("Use LocalTime to preserve fractional seconds");
			time = sql.toLocalTime();
		} else if (value instanceof CharSequence text) {
			try {
				time = LocalTime.parse(text);
			} catch (java.time.DateTimeException ex) {
				throw new IllegalArgumentException("Databricks TIME requires ISO local time without a date or offset",
						ex);
			}
		} else
			throw new IllegalArgumentException("Databricks TIME requires LocalTime or ISO local-time text");
		int divisor = 1;
		for (int i = precision; i < 9; i++)
			divisor *= 10;
		if (time.getNano() % divisor != 0)
			throw new IllegalArgumentException("Explicit rounding is required for TIME(" + precision + ")");
		return time.toString();
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		String value = rs.getString(index);
		return value == null ? null : LocalTime.parse(value);
	}

	@Override
	public Object getObject(ResultSet rs, String name) throws SQLException {
		String value = rs.getString(name);
		return value == null ? null : LocalTime.parse(value);
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value) throws SQLException {
		setObject(statement, index, value, new Column());
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value, Column column) throws SQLException {
		String text = encode(value, column);
		if (text == null)
			statement.setNull(index, Types.VARCHAR);
		else
			statement.setString(index, text);
	}

	@Override
	public String readExpression(String expression, Column column) {
		precision(column);
		return "CAST(" + expression + " AS STRING)";
	}

	@Override
	public String writeExpression(String expression, Column column) {
		return "CAST(" + expression + " AS TIME(" + precision(column) + "))";
	}
}
