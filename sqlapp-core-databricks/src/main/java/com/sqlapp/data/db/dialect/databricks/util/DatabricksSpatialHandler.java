package com.sqlapp.data.db.dialect.databricks.util;

import java.io.Serializable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.*;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/** Geometry EWKB retains SRID; geography WKB has the fixed SRID 4326. */
public final class DatabricksSpatialHandler implements JdbcTypeHandler, Serializable {
	private static final long serialVersionUID = 1L;
	private static final Pattern TYPE = Pattern.compile("(?i)^(GEOMETRY|GEOGRAPHY)\\s*\\(\\s*(\\d+)\\s*\\)$");
	private final boolean geography;

	public DatabricksSpatialHandler(boolean geography) {
		this.geography = geography;
	}

	@Override
	public boolean supportsOtherJdbcBinding() {
		return true;
	}

	static Column nestedColumn(String declaration) {
		Column column = new Column().setDataTypeName(declaration).setDataType(
				declaration.stripLeading().toUpperCase(Locale.ROOT).startsWith("GEOGRAPHY") ? DataType.GEOGRAPHY
						: DataType.GEOMETRY);
		definition(column);
		return column;
	}

	public static String definition(Column column) {
		var matcher = TYPE.matcher(column.getDataTypeName() == null ? "" : column.getDataTypeName().strip());
		if (!matcher.matches())
			throw new IllegalArgumentException("Specify GEOMETRY(srid) or GEOGRAPHY(4326); ANY cannot be persisted");
		String kind = matcher.group(1).toUpperCase(Locale.ROOT);
		int srid = Integer.parseInt(matcher.group(2));
		if (column.getDataType() != (kind.equals("GEOGRAPHY") ? DataType.GEOGRAPHY : DataType.GEOMETRY))
			throw new IllegalArgumentException("Spatial dataType conflicts with dataTypeName");
		if (kind.equals("GEOGRAPHY") && srid != 4326)
			throw new IllegalArgumentException("Databricks GEOGRAPHY requires SRID 4326");
		if (column.getLength() != null || column.getScale() != null || column.getArrayDimension() != 0)
			throw new IllegalArgumentException(
					"Spatial columns require a native SRID declaration without length/scale/array dimensions");
		if (column.getDomain() != null || column.getTypeStructure() != null)
			throw new IllegalArgumentException(
					"Spatial scalar columns cannot also declare a domain or anonymous type structure");
		return kind + "(" + srid + ")";
	}

	public byte[] exact(Object value, Column column) {
		String declaration = definition(column);
		if (geography != (column.getDataType() == DataType.GEOGRAPHY))
			throw new IllegalArgumentException("Spatial handler/type mismatch");
		if (value == null)
			return null;
		if (!(value instanceof byte[] bytes))
			throw new IllegalArgumentException("Spatial values require byte[]: GEOMETRY EWKB or GEOGRAPHY WKB");
		if (bytes.length < 5 || bytes[0] != 0 && bytes[0] != 1)
			throw new IllegalArgumentException("Invalid spatial binary header");
		ByteBuffer header = ByteBuffer.wrap(bytes)
				.order(bytes[0] == 1 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
		boolean hasSrid = (header.getInt(1) & 0x20000000) != 0;
		if (geography && hasSrid)
			throw new IllegalArgumentException("GEOGRAPHY requires WKB without an embedded EWKB SRID");
		if (!geography) {
			if (hasSrid && bytes.length < 9)
				throw new IllegalArgumentException("Missing EWKB SRID bytes");
			int actual = hasSrid ? header.getInt(5) : 0;
			int expected = Integer
					.parseInt(declaration.substring(declaration.indexOf('(') + 1, declaration.length() - 1));
			if (actual != expected)
				throw new IllegalArgumentException("EWKB SRID does not match the column SRID");
		}
		return bytes;
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		String value = rs.getString(index);
		return value == null ? null : HexFormat.of().parseHex(value);
	}

	@Override
	public Object getObject(ResultSet rs, String name) throws SQLException {
		String value = rs.getString(name);
		return value == null ? null : HexFormat.of().parseHex(value);
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value) throws SQLException {
		throw new SQLException("Spatial binding requires the owning Column and its SRID");
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value, Column column) throws SQLException {
		byte[] bytes = exact(value, column);
		if (bytes == null)
			statement.setNull(index, Types.VARCHAR);
		else
			statement.setString(index, HexFormat.of().formatHex(bytes));
	}

	@Override
	public String readExpression(String expression, Column column) {
		definition(column);
		return "hex(" + (geography ? "st_aswkb(" : "st_asewkb(") + expression + ", 'NDR'))";
	}

	@Override
	public String writeExpression(String expression, Column column) {
		String type = definition(column);
		String value = (geography ? "st_geogfromwkb(unhex(" : "st_geomfromewkb(unhex(") + expression + "))";
		// GEOMETRY(ANY) cannot be cast to a fixed SRID. exact() has already checked
		// the EWKB SRID; a literal equal SRID pins the SQL type without moving
		// coordinates.
		return geography ? value
				: "st_setsrid(" + value + ", " + type.substring(type.indexOf('(') + 1, type.length() - 1) + ")";
	}

	public String literal(Object value, Column column) {
		byte[] bytes = exact(value, column);
		return writeExpression(bytes == null ? "NULL" : "'" + HexFormat.of().formatHex(bytes) + "'", column);
	}
}
