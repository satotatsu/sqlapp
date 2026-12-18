/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.interval.Interval;
import com.sqlapp.data.interval.IntervalValue;
import com.sqlapp.data.interval.IntervalYearToDay;
import com.sqlapp.data.interval.IntervalHourToSecond;
import com.sqlapp.data.schemas.Column;

/**
 * Exact HiRDB decimal interval binding: YYYYMMDD and HHMMSS, both with scale
 * zero.
 */
public final class HiRDBIntervalJdbcTypeHandler implements JdbcTypeHandler {
	private final DataType type;

	/**
	 * Creates an interval handler.
	 *
	 * @param type YEAR TO DAY or HOUR TO SECOND
	 */
	public HiRDBIntervalJdbcTypeHandler(DataType type) {
		if (type != DataType.INTERVAL_YEAR_TO_DAY && type != DataType.INTERVAL_HOUR_TO_SECOND)
			throw new IllegalArgumentException("Unsupported HiRDB interval: " + type);
		this.type = type;
	}

	@Override
	public boolean supportsOtherJdbcBinding() {
		return true;
	}

	@Override
	public String readExpression(String column, Column model) {
		return "CAST(" + column + " AS DECIMAL(" + width() + ",0))";
	}

	@Override
	public String writeExpression(String expression, Column model) {
		return "CAST(CAST(" + expression + " AS DECIMAL(" + width() + ",0)) AS "
				+ (type == DataType.INTERVAL_YEAR_TO_DAY ? "INTERVAL YEAR TO DAY" : "INTERVAL HOUR TO SECOND") + ")";
	}

	private int width() {
		return type == DataType.INTERVAL_YEAR_TO_DAY ? 8 : 6;
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return read(rs.getBigDecimal(index));
	}

	@Override
	public Object getObject(ResultSet rs, String name) throws SQLException {
		return read(rs.getBigDecimal(name));
	}

	private Object read(BigDecimal value) throws SQLException {
		try {
			return decode(value);
		} catch (RuntimeException ex) {
			throw new SQLException("Invalid HiRDB " + type + " decimal: " + value, ex);
		}
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value) throws SQLException {
		if (value == null) {
			statement.setNull(index, Types.DECIMAL);
			return;
		}
		try {
			statement.setBigDecimal(index, encode(value));
		} catch (RuntimeException ex) {
			throw new SQLException("Cannot bind HiRDB " + type + " without precision loss", ex);
		}
	}

	/**
	 * Converts a canonical interval to the documented packed-decimal value.
	 *
	 * @param input interval, canonical ISO interval text, or native BigDecimal
	 * @return exact scale-zero decimal
	 */
	public BigDecimal encode(Object input) {
		if (input instanceof BigDecimal decimal)
			input = decode(decimal);
		IntervalValue value = input instanceof Interval interval ? interval.toIntervalValue()
				: input instanceof IntervalValue interval ? interval
						: input instanceof String text ? IntervalValue.parse(text) : null;
		if (value == null)
			throw new IllegalArgumentException(
					"HiRDB interval requires an Interval, IntervalValue, ISO interval text or BigDecimal");
		long nativeValue;
		if (type == DataType.INTERVAL_YEAR_TO_DAY) {
			if (!value.timePart().isZero() || Long.signum(value.months()) * Long.signum(value.days()) < 0)
				throw new IllegalArgumentException("HiRDB YEAR TO DAY cannot represent time or mixed signs");
			long months = Math.absExact(value.months()), days = Math.absExact(value.days());
			if (months / 12 > 9999 || days > 99)
				throw new IllegalArgumentException("HiRDB YEAR TO DAY exceeds 9999 years / 99 days");
			nativeValue = months / 12 * 10000 + months % 12 * 100 + days;
			if (value.months() < 0 || value.days() < 0)
				nativeValue = -nativeValue;
		} else {
			if (value.months() != 0 || value.timePart().getNano() != 0)
				throw new IllegalArgumentException(
						"HiRDB HOUR TO SECOND cannot represent months or fractional seconds");
			long seconds = Math.addExact(Math.multiplyExact(value.days(), 86400), value.timePart().getSeconds());
			long magnitude = Math.absExact(seconds);
			if (magnitude > 99 * 3600 + 59 * 60 + 59)
				throw new IllegalArgumentException("HiRDB HOUR TO SECOND exceeds 99:59:59");
			nativeValue = magnitude / 3600 * 10000 + magnitude / 60 % 60 * 100 + magnitude % 60;
			if (seconds < 0)
				nativeValue = -nativeValue;
		}
		return BigDecimal.valueOf(nativeValue);
	}

	/**
	 * Decodes the driver's decimal representation without floating-point
	 * conversion.
	 *
	 * @param value native decimal, or null
	 * @return typed canonical interval, or null
	 */
	public Interval decode(BigDecimal value) {
		if (value == null)
			return null;
		BigInteger integer = value.toBigIntegerExact();
		long raw = integer.abs().longValueExact();
		Interval result;
		if (type == DataType.INTERVAL_YEAR_TO_DAY) {
			long years = raw / 10000, months = raw / 100 % 100, days = raw % 100;
			if (years > 9999 || years * 12 + months > 9999 * 12 + 11)
				throw new IllegalArgumentException("HiRDB YEAR TO DAY is out of range");
			result = new IntervalYearToDay((int) years, (int) months, (int) days);
		} else {
			long hours = raw / 10000, minutes = raw / 100 % 100, seconds = raw % 100;
			long total = Math.addExact(Math.addExact(Math.multiplyExact(hours, 3600), minutes * 60), seconds);
			if (total > 99 * 3600 + 59 * 60 + 59)
				throw new IllegalArgumentException("HiRDB HOUR TO SECOND is out of range");
			result = new IntervalHourToSecond((int) (total / 3600), (int) (total / 60 % 60), (int) (total % 60));
		}
		if (integer.signum() < 0)
			result.scale(-1);
		return result;
	}

	/**
	 * Produces a HiRDB decimal constant, including the required decimal point.
	 *
	 * @param input canonical interval
	 * @return native decimal SQL literal
	 */
	public String literal(Object input) {
		BigDecimal value = encode(input);
		int width = type == DataType.INTERVAL_YEAR_TO_DAY ? 8 : 6;
		return (value.signum() < 0 ? "-" : "")
				+ String.format(java.util.Locale.ROOT, "%0" + width + "d", value.abs().longValueExact()) + ".";
	}
}
