package com.sqlapp.data.db.dialect.postgres;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

import org.postgresql.util.PGobject;

import com.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/**
 * Uses typed PostgreSQL parameters rather than narrowing oid8 to signed bigint.
 */
final class PostgresObjectIdentifierJdbcTypeHandler extends DefaultJdbcTypeHandler {
	private static final long serialVersionUID = 1L;
	private final String type;

	PostgresObjectIdentifierJdbcTypeHandler(String type) {
		super(java.sql.JDBCType.OTHER);
		this.type = type;
	}

	private Object read(String value) {
		return "oid8".equals(type) ? new PostgresOid8Converter().convertObject(value) : value;
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return read(rs.getString(index));
	}

	@Override
	public Object getObject(ResultSet rs, String label) throws SQLException {
		return read(rs.getString(label));
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value) throws SQLException {
		if (value == null) {
			statement.setNull(index, Types.OTHER);
			return;
		}
		var pg = new PGobject();
		pg.setType(type);
		Object converted = value instanceof PGobject object ? object.getValue() : value;
		pg.setValue("oid8".equals(type) && converted != null
				? new PostgresOid8Converter().convertObject(converted).toString()
				: converted == null ? null : converted.toString());
		statement.setObject(index, pg);
	}

	@Override
	public Object getObject(ResultSet rs, int index, Column column) throws SQLException {
		if (column.getArrayDimension() == 0)
			return getObject(rs, index);
		var array = rs.getArray(index);
		if (array == null)
			return null;
		try {
			return convertArray(array.getArray());
		} finally {
			array.free();
		}
	}

	private Object convertArray(Object value) {
		if (value == null)
			return null;
		if (!value.getClass().isArray())
			return read(value.toString());
		Object[] result = new Object[java.lang.reflect.Array.getLength(value)];
		for (int i = 0; i < result.length; i++)
			result[i] = convertArray(java.lang.reflect.Array.get(value, i));
		return result;
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value, Column column) throws SQLException {
		if (column.getArrayDimension() == 0 || value == null) {
			setObject(statement, index, value);
			return;
		}
		if (value instanceof java.sql.Array array)
			value = array.getArray();
		if (!value.getClass().isArray())
			throw new IllegalArgumentException(type + "[] requires an array value.");
		var pg = new PGobject();
		pg.setType("_" + type);
		pg.setValue(arrayText(value));
		statement.setObject(index, pg);
	}

	private String arrayText(Object array) {
		var text = new java.util.ArrayList<String>();
		for (int i = 0; i < java.lang.reflect.Array.getLength(array); i++) {
			Object item = java.lang.reflect.Array.get(array, i);
			if (item == null)
				text.add("NULL");
			else if (item.getClass().isArray())
				text.add(arrayText(item));
			else {
				String scalar = "oid8".equals(type) ? new PostgresOid8Converter().convertObject(item).toString()
						: item.toString();
				text.add("\"" + scalar.replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
			}
		}
		return "{" + String.join(",", text) + "}";
	}
}
