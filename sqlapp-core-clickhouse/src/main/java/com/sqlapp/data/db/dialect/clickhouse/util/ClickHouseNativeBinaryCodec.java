/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * One typed RowBinary field. The type header prevents accidental binary
 * reinterpretation.
 */
public final class ClickHouseNativeBinaryCodec {
	private ClickHouseNativeBinaryCodec() {
	}

	public static String header(String type) {
		ClickHouseTypes.validate(type);
		return "SQLAPP_CH_RB1:" + Base64.getEncoder().encodeToString(type.getBytes(StandardCharsets.UTF_8)) + ":";
	}

	public static byte[] pack(String type, byte[] payload) {
		byte[] header = header(type).getBytes(StandardCharsets.US_ASCII);
		byte[] value = Arrays.copyOf(header, header.length + payload.length);
		System.arraycopy(payload, 0, value, header.length, payload.length);
		return value;
	}

	public static byte[] payload(String type, byte[] value) {
		byte[] header = header(type).getBytes(StandardCharsets.US_ASCII);
		if (value.length < header.length || !Arrays.equals(header, 0, header.length, value, 0, header.length))
			throw new IllegalArgumentException("ClickHouse native value type/version differs from target " + type
					+ "; use an explicit conversion instead of binary reinterpretation");
		return Arrays.copyOfRange(value, header.length, value.length);
	}

	public static String literal(String text) {
		return "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'";
	}

	public static String structure(String type) {
		return literal("_sqlapp_native_value " + type);
	}

	public static String readExpression(String expression, String type) {
		return "hex(concat(" + literal(header(type)) + ", formatRow('RowBinary', " + expression + ")))";
	}

	public static String writeExpression(String expression, String type) {
		// Column-aware binding validates/removes the type header and sends ASCII
		// hex. This avoids JDBC versions whose setBytes/getBytes pass through UTF-8.
		return "(SELECT _sqlapp_native_value FROM format('RowBinary', " + structure(type) + ", unhex(" + expression
				+ ")))";
	}

	/**
	 * Uses the runtime driver's public writer without a published driver
	 * dependency.
	 */
	public static byte[] encode(String type, Object value) throws SQLException {
		try {
			Class<?> columnClass = Class.forName("com.clickhouse.data.ClickHouseColumn");
			Object column = columnClass.getMethod("of", String.class, String.class).invoke(null, "_sqlapp_native_value",
					type);
			Class<?> schemaClass = Class.forName("com.clickhouse.client.api.metadata.TableSchema");
			Object schema = schemaClass.getConstructor(java.util.Collection.class).newInstance(List.of(column));
			Class<?> formatClass = Class.forName("com.clickhouse.data.ClickHouseFormat");
			Object format = formatClass.getField("RowBinary").get(null);
			Class<?> writerClass = Class.forName("com.clickhouse.client.api.data_formats.RowBinaryFormatWriter");
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			Object writer = writerClass.getConstructor(java.io.OutputStream.class, schemaClass, formatClass)
					.newInstance(bytes, schema, format);
			writerClass.getMethod("setValue", int.class, Object.class).invoke(writer, 1, value);
			writerClass.getMethod("commitRow").invoke(writer);
			return pack(type, bytes.toByteArray());
		} catch (InvocationTargetException e) {
			throw new SQLException("ClickHouse driver cannot encode native value as " + type, e.getCause());
		} catch (ReflectiveOperationException | LinkageError e) {
			throw new SQLException(
					"Native Java values require the ClickHouse JDBC 0.9.8 RowBinary writer API; alternatively supply SQLapp typed RowBinary bytes from the JDBC read projection",
					e);
		}
	}
}
