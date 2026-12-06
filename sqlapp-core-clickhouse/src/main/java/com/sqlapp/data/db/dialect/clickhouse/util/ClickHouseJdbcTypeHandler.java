/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import java.io.Serializable;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.datatype.DataType;

/**
 * Uses the ClickHouse driver's exact native Java values, including BigInteger.
 */
public final class ClickHouseJdbcTypeHandler implements JdbcTypeHandler, Serializable {
	private static final long serialVersionUID = 1L;

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return rs.getObject(index);
	}

	@Override
	public Object getObject(ResultSet rs, String label) throws SQLException {
		return rs.getObject(label);
	}

	@Override
	public Object getObject(ResultSet rs, int index, Column column) throws SQLException {
		if ("true".equals(column.getSpecifics().get("clickhouse.string_text"))) {
			String hex = rs.getString(index);
			if (hex == null)
				return null;
			try {
				return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
						.decode(java.nio.ByteBuffer.wrap(java.util.HexFormat.of().parseHex(hex))).toString();
			} catch (java.nio.charset.CharacterCodingException | IllegalArgumentException failure) {
				int row = 0;
				try {
					row = rs.getRow();
				} catch (SQLException ignored) {
					/* Driver may not expose a row ordinal. */ }
				throw new SQLException("ClickHouse text is not valid UTF-8: " + column.getTableName() + "."
						+ column.getName() + "; read row " + (row > 0 ? row : "position unavailable"));
			}
		}
		if (temporal(column)) {
			String value = rs.getString(index);
			return value == null ? null
					: java.time.LocalDateTime.parse(value.replace(' ', 'T')).atOffset(java.time.ZoneOffset.UTC);
		}
		if (column.getDataType() == DataType.OTHER) {
			String actual = rs.getMetaData().getColumnTypeName(index);
			if (!actual.equals("String") && !actual.equals("Nullable(String)"))
				throw new SQLException(
						"ClickHouse native values require Options.jdbcRead=true and the SQLapp SELECT projection: "
								+ column.getName());
			String hex = rs.getString(index);
			return hex == null ? null : java.util.HexFormat.of().parseHex(hex);
		}
		// ClickHouse String is arbitrary bytes, not necessarily UTF-8. In
		// particular FixedString padding must not be trimmed by CHAR converters.
		if (column.getDataType() == DataType.VARBINARY) {
			String hex = rs.getString(index);
			return hex == null ? null : java.util.HexFormat.of().parseHex(hex);
		}
		return rs.getObject(index);
	}

	@Override
	public void setObject(PreparedStatement stmt, int index, Object value) throws SQLException {
		if (value instanceof byte[] bytes)
			stmt.setBytes(index, bytes);
		else
			stmt.setObject(index, value);
	}

	@Override
	public String readExpression(String expression, Column column) {
		if ("true".equals(column.getSpecifics().get("clickhouse.string_text")))
			return "hex(" + expression + ")";
		if (temporal(column))
			return "toString(toTimeZone(" + expression + ", 'UTC'))";
		if (column.getDataType() == DataType.VARBINARY)
			return "hex(" + expression + ")";
		if (column.getDataType() != DataType.OTHER)
			return expression;
		return ClickHouseNativeBinaryCodec.readExpression(expression, column.getDataTypeName());
	}

	@Override
	public String writeExpression(String expression, Column column) {
		if (exactNumber(column)) {
			var dialect = column.getDialect() instanceof com.sqlapp.data.db.dialect.clickhouse.ClickHouse
					? column.getDialect()
					: com.sqlapp.data.db.dialect.clickhouse.DialectHolder.defaultDialect;
			return "CAST(" + expression + " AS " + dialect.createSqlBuilder().addTypeDefinition(column) + ")";
		}
		if (temporal(column)) {
			String nativeType = column.getDataTypeName();
			int precision = 9;
			String zone = column.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE && nativeType == null ? "UTC" : null;
			if (nativeType != null) {
				var matcher = java.util.regex.Pattern.compile("DateTime64\\(\\s*(\\d+)(?:\\s*,\\s*'([^']+)')?.*")
						.matcher(nativeType.replace("Nullable(", ""));
				if (matcher.matches()) {
					precision = Integer.parseInt(matcher.group(1));
					zone = matcher.group(2);
				} else if (nativeType.contains("DateTime(")) {
					precision = 0;
					var tz = java.util.regex.Pattern.compile(".*DateTime\\('([^']+)'\\).*?").matcher(nativeType);
					if (tz.matches())
						zone = tz.group(1);
				} else if (nativeType.contains("DateTime"))
					precision = 0;
			}
			return "parseDateTime64BestEffort(" + expression + ", " + precision
					+ (zone == null ? "" : ", " + ClickHouseNativeBinaryCodec.literal(zone)) + ")";
		}
		if (column.getDataType() == DataType.VARBINARY)
			return "unhex(" + expression + ")";
		if (column.getDataType() != DataType.OTHER)
			return expression;
		return ClickHouseNativeBinaryCodec.writeExpression(expression, column.getDataTypeName());
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value, Column column) throws SQLException {
		if (exactNumber(column)) {
			statement.setString(index, value == null ? null : value.toString());
			return;
		}
		if (temporal(column)) {
			if (value instanceof java.sql.Timestamp timestamp)
				value = timestamp.toLocalDateTime();
			if (value instanceof java.time.Instant instant)
				value = instant.atOffset(java.time.ZoneOffset.UTC);
			if (value instanceof java.time.ZonedDateTime time)
				value = time.toOffsetDateTime();
			statement.setString(index, value == null ? null : value.toString());
			return;
		}
		if (column.getDataType() == DataType.VARBINARY) {
			if (value == null)
				statement.setString(index, null);
			else if (value instanceof byte[] bytes)
				statement.setString(index, java.util.HexFormat.of().formatHex(bytes));
			else
				throw new SQLException("ClickHouse binary column requires byte[]: " + column.getName());
			return;
		}
		if (column.getDataType() != DataType.OTHER) {
			setObject(statement, index, value);
			return;
		}
		byte[] encoded = value instanceof byte[] bytes ? bytes
				: ClickHouseNativeBinaryCodec.encode(column.getDataTypeName(), value);
		byte[] payload = ClickHouseNativeBinaryCodec.payload(column.getDataTypeName(), encoded);
		statement.setString(index, java.util.HexFormat.of().formatHex(payload));
	}

	@Override
	public boolean supportsOtherJdbcBinding() {
		return true;
	}

	private static boolean temporal(Column column) {
		return column.getDataType() == DataType.TIMESTAMP || column.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE;
	}

	private static boolean exactNumber(Column column) {
		return switch (column.getDataType()) {
		case TINYINT, SMALLINT, INT, BIGINT, HUGEINT, UTINYINT, USMALLINT, UINT, UBIGINT, DECIMAL, NUMERIC -> true;
		default -> false;
		};
	}
}
