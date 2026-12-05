/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.io.Serializable;
import java.sql.*;
import java.time.*;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/**
 * DATE/NTZ are wall-clock values; TIMESTAMP is transported as UTC epoch
 * microseconds.
 */
public final class DatabricksTemporalHandler implements JdbcTypeHandler, Serializable {
	private static final long serialVersionUID = 1L;

	public enum Kind {
		DATE, LOCAL_TIMESTAMP, INSTANT
	}

	private final Kind kind;

	public DatabricksTemporalHandler(Kind kind) {
		this.kind = kind;
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return decode(rs.getString(index));
	}

	@Override
	public Object getObject(ResultSet rs, String label) throws SQLException {
		return decode(rs.getString(label));
	}

	private Object decode(String s) {
		if (s == null)
			return null;
		return switch (kind) {
		case DATE -> LocalDate.parse(s);
		case LOCAL_TIMESTAMP -> LocalDateTime.parse(s.replace(' ', 'T'));
		case INSTANT -> {
			long n = Long.parseLong(s);
			yield Instant.ofEpochSecond(Math.floorDiv(n, 1000000), Math.floorMod(n, 1000000) * 1000);
		}
		};
	}

	public String encode(Object value) {
		if (value == null)
			return null;
		if (kind == Kind.DATE) {
			LocalDate d = value instanceof LocalDate v ? v
					: value instanceof java.sql.Date v ? v.toLocalDate() : LocalDate.parse(value.toString());
			return d.toString();
		}
		if (kind == Kind.LOCAL_TIMESTAMP) {
			LocalDateTime t = value instanceof LocalDateTime v ? v
					: value instanceof Timestamp v ? v.toLocalDateTime()
							: LocalDateTime.parse(value.toString().replace(' ', 'T'));
			micros(t.getNano());
			return t.toString().replace('T', ' ');
		}
		Instant t = value instanceof Instant v ? v
				: value instanceof Timestamp v ? v.toInstant()
						: value instanceof OffsetDateTime v ? v.toInstant()
								: value instanceof ZonedDateTime v ? v.toInstant() : Instant.parse(value.toString());
		micros(t.getNano());
		return Long.toString(Math.addExact(Math.multiplyExact(t.getEpochSecond(), 1000000), t.getNano() / 1000));
	}

	private void micros(int nanos) {
		if (nanos % 1000 != 0)
			throw new IllegalArgumentException(
					"Databricks timestamps preserve at most six fractional digits; explicit rounding is required");
	}

	@Override
	public void setObject(PreparedStatement st, int index, Object value) throws SQLException {
		if (value == null)
			st.setNull(index, Types.VARCHAR);
		else
			st.setString(index, encode(value));
	}

	@Override
	public String readExpression(String e, Column c) {
		return switch (kind) {
		case DATE -> "CAST(" + e + " AS STRING)";
		case LOCAL_TIMESTAMP -> "date_format(" + e + ", 'yyyy-MM-dd HH:mm:ss.SSSSSS')";
		case INSTANT -> "CAST(unix_micros(" + e + ") AS STRING)";
		};
	}

	@Override
	public String writeExpression(String e, Column c) {
		return switch (kind) {
		case DATE -> "CAST(" + e + " AS DATE)";
		case LOCAL_TIMESTAMP -> "CAST(" + e + " AS TIMESTAMP_NTZ)";
		case INSTANT -> "timestamp_micros(CAST(" + e + " AS BIGINT))";
		};
	}
}
