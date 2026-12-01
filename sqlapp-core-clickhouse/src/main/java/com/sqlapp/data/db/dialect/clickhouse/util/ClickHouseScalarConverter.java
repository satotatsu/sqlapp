/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.UUID;
import com.sqlapp.data.converter.DefaultConverter;
import com.sqlapp.data.db.datatype.DataType;

/**
 * Preserves native JDBC values and reconstructs their lossless file
 * representations.
 */
public final class ClickHouseScalarConverter extends DefaultConverter {
	private static final long serialVersionUID = 1L;
	private final DataType type;

	public ClickHouseScalarConverter(DataType type) {
		this.type = type;
	}

	@Override
	public Object convertObject(Object value) {
		value = super.convertObject(value);
		if (value instanceof byte[] bytes && type.isCharacter()) {
			try {
				return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
						.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
			} catch (java.nio.charset.CharacterCodingException failure) {
				throw new IllegalArgumentException("ClickHouse bytes are not valid UTF-8 text", failure);
			}
		}
		if (!(value instanceof String text))
			return value;
		return switch (type) {
		case TINYINT, SMALLINT, INT, BIGINT, HUGEINT, UTINYINT, USMALLINT, UINT, UBIGINT -> new BigInteger(text);
		case DECIMAL, NUMERIC -> new BigDecimal(text);
		case REAL -> Float.valueOf(text);
		case DOUBLE -> Double.valueOf(text);
		case BOOLEAN -> {
			if (text.equalsIgnoreCase("true") || text.equals("1"))
				yield true;
			if (text.equalsIgnoreCase("false") || text.equals("0"))
				yield false;
			throw new IllegalArgumentException("Invalid ClickHouse boolean value");
		}
		case DATE -> LocalDate.parse(text);
		case TIMESTAMP, TIMESTAMP_WITH_TIMEZONE -> {
			String iso = text.replace(' ', 'T');
			try {
				yield OffsetDateTime.parse(iso);
			} catch (java.time.format.DateTimeParseException e) {
				yield LocalDateTime.parse(iso);
			}
		}
		case UUID -> UUID.fromString(text);
		default -> value;
		};
	}

	@Override
	public Object convertObject(Object value, java.sql.Connection connection) {
		return convertObject(value);
	}

	@Override
	public Object copy(Object value) {
		return convertObject(value);
	}
}
