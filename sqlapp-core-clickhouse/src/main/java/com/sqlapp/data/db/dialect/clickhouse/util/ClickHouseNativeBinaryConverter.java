/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import java.util.Base64;
import com.sqlapp.data.converter.DefaultConverter;

/**
 * Portable envelope for typed RowBinary values, including nested binary
 * strings.
 */
public final class ClickHouseNativeBinaryConverter extends DefaultConverter {
	private static final long serialVersionUID = 1L;
	private static final String PREFIX = "sqlapp-clickhouse-rowbinary-v1:";
	private final String type;

	public ClickHouseNativeBinaryConverter(String type) {
		this.type = type;
	}

	@Override
	public Object convertObject(Object value) {
		if (value instanceof String text && text.startsWith(PREFIX)) {
			try {
				byte[] valueBytes = Base64.getDecoder().decode(text.substring(PREFIX.length()));
				ClickHouseNativeBinaryCodec.payload(type, valueBytes);
				return valueBytes;
			} catch (IllegalArgumentException e) {
				throw new IllegalArgumentException("Invalid or mismatched ClickHouse native binary envelope", e);
			}
		}
		return super.convertObject(value);
	}

	@Override
	public String format(Object value) {
		value = convertObject(value);
		if (value == null)
			return null;
		if (!(value instanceof byte[])) {
			try {
				value = ClickHouseNativeBinaryCodec.encode(type, value);
			} catch (java.sql.SQLException e) {
				throw new IllegalArgumentException(
						"Cannot export ClickHouse native value; use the SQLapp JDBC read projection", e);
			}
		}
		byte[] bytes = (byte[]) value;
		ClickHouseNativeBinaryCodec.payload(type, bytes);
		return PREFIX + Base64.getEncoder().encodeToString(bytes);
	}

	@Override
	public Object copy(Object value) {
		Object converted = convertObject(value);
		return converted instanceof byte[] bytes ? bytes.clone() : converted;
	}

	@Override
	public Object convertObject(Object value, java.sql.Connection connection) {
		return convertObject(value);
	}
}
