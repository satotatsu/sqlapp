/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.sqlapp.data.db.dialect.Dialect;

/** Exact native SQL literals; unsupported aggregate states fail explicitly. */
public final class ClickHouseLiterals {
	private static final DateTimeFormatter LOCAL_TIMESTAMP = new DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd HH:mm:ss").appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).toFormatter();

	private ClickHouseLiterals() {
	}

	public static String literal(Object value, String type, Dialect dialect) {
		if (value == null)
			return "NULL";
		ClickHouseTypes.validate(type);
		return "CAST(" + expression(value, type.strip(), dialect) + " AS " + type + ")";
	}

	private static String expression(Object value, String type, Dialect dialect) {
		if (value == null)
			return "NULL";
		for (String wrapper : List.of("Nullable", "LowCardinality"))
			if (type.startsWith(wrapper + "("))
				return expression(value, type.substring(wrapper.length() + 1, type.length() - 1).strip(), dialect);
		if (type.startsWith("AggregateFunction(") || type.startsWith("Dynamic") || type.startsWith("Variant(")
				|| type.startsWith("Nested("))
			throw new IllegalArgumentException(
					"ClickHouse SQL literal requires an explicitly typed value/transport for " + type);
		if (type.startsWith("SimpleAggregateFunction(")) {
			var arguments = arguments(type);
			return expression(value, arguments.getLast(), dialect);
		}
		if (type.startsWith("Array(")) {
			List<?> values = sequence(value);
			List<String> parts = new ArrayList<>();
			String item = arguments(type).getFirst();
			for (Object element : values)
				parts.add(expression(element, item, dialect));
			return "[" + String.join(", ", parts) + "]";
		}
		if (type.startsWith("Map(")) {
			if (!(value instanceof Map<?, ?> map))
				throw unsupported(value, type);
			var arguments = arguments(type);
			List<String> parts = new ArrayList<>();
			for (var entry : map.entrySet()) {
				parts.add(expression(entry.getKey(), arguments.get(0), dialect));
				parts.add(expression(entry.getValue(), arguments.get(1), dialect));
			}
			return "map(" + String.join(", ", parts) + ")";
		}
		if (type.startsWith("Tuple(")) {
			var arguments = arguments(type);
			List<?> values = value instanceof Map<?, ?> ? null : sequence(value);
			if (values != null && values.size() != arguments.size())
				throw new IllegalArgumentException("ClickHouse tuple arity mismatch: " + type);
			List<String> parts = new ArrayList<>();
			for (int i = 0; i < arguments.size(); i++) {
				String arg = arguments.get(i);
				int separator = fieldSeparator(arg);
				String field = separator < 0 ? null : unquote(arg.substring(0, separator));
				String itemType = separator < 0 ? arg : arg.substring(separator).strip();
				Object item;
				if (value instanceof Map<?, ?> map) {
					if (field == null || !map.containsKey(field))
						throw new IllegalArgumentException("Missing ClickHouse tuple field: " + field);
					item = map.get(field);
				} else
					item = values.get(i);
				parts.add(expression(item, itemType, dialect));
			}
			return "tuple(" + String.join(", ", parts) + ")";
		}
		if (value instanceof byte[] bytes)
			return "unhex(" + dialect.toStringLiteral(HexFormat.of().formatHex(bytes)) + ")";
		if (value instanceof Boolean bool)
			return bool ? "true" : "false";
		if (value instanceof BigDecimal decimal)
			return "CAST(" + dialect.toStringLiteral(decimal.toPlainString()) + " AS " + type + ")";
		if (value instanceof BigInteger integer)
			return "CAST(" + dialect.toStringLiteral(integer.toString()) + " AS " + type + ")";
		if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
			return value.toString();
		if (value instanceof Float number)
			return Float.isFinite(number) ? number.toString()
					: dialect.toStringLiteral(number.isNaN() ? "nan" : number > 0 ? "inf" : "-inf");
		if (value instanceof Double number)
			return Double.isFinite(number) ? number.toString()
					: dialect.toStringLiteral(number.isNaN() ? "nan" : number > 0 ? "inf" : "-inf");
		if (value instanceof OffsetDateTime time)
			return instant(time.toInstant());
		if (value instanceof ZonedDateTime time)
			return instant(time.toInstant());
		if (value instanceof Instant time)
			return instant(time);
		if (value instanceof java.sql.Timestamp time)
			return dialect.toStringLiteral(LOCAL_TIMESTAMP.format(time.toLocalDateTime()));
		if (value instanceof LocalDateTime time)
			return dialect.toStringLiteral(LOCAL_TIMESTAMP.format(time));
		if (value instanceof java.time.LocalDate || value instanceof java.sql.Date || value instanceof UUID
				|| value instanceof CharSequence)
			return dialect.toStringLiteral(value.toString());
		if (value instanceof java.net.InetAddress address)
			return dialect.toStringLiteral(address.getHostAddress());
		throw unsupported(value, type);
	}

	private static String instant(Instant value) {
		BigInteger nanos = BigInteger.valueOf(value.getEpochSecond()).multiply(BigInteger.valueOf(1_000_000_000L))
				.add(BigInteger.valueOf(value.getNano()));
		return "fromUnixTimestamp64Nano(" + nanos.longValueExact() + ")";
	}

	private static List<?> sequence(Object value) {
		if (value instanceof List<?> list)
			return list;
		if (value.getClass().isArray()) {
			List<Object> list = new ArrayList<>();
			for (int i = 0; i < Array.getLength(value); i++)
				list.add(Array.get(value, i));
			return list;
		}
		throw unsupported(value, "Array/Tuple");
	}

	private static IllegalArgumentException unsupported(Object value, String type) {
		return new IllegalArgumentException("Unsupported ClickHouse " + type + " value: " + value.getClass().getName());
	}

	static List<String> arguments(String type) {
		String body = type.substring(type.indexOf('(') + 1, type.length() - 1);
		List<String> result = new ArrayList<>();
		int depth = 0, start = 0;
		char quote = 0;
		for (int i = 0; i < body.length(); i++) {
			char c = body.charAt(i);
			if (quote != 0) {
				if (c == '\\')
					i++;
				else if (c == quote) {
					if (i + 1 < body.length() && body.charAt(i + 1) == quote)
						i++;
					else
						quote = 0;
				}
			} else if (c == '\'' || c == '`' || c == '"')
				quote = c;
			else if (c == '(')
				depth++;
			else if (c == ')')
				depth--;
			else if (c == ',' && depth == 0) {
				result.add(body.substring(start, i).strip());
				start = i + 1;
			}
		}
		if (!body.isBlank())
			result.add(body.substring(start).strip());
		return result;
	}

	static int fieldSeparator(String field) {
		char quote = 0;
		for (int i = 0; i < field.length(); i++) {
			char c = field.charAt(i);
			if (quote != 0) {
				if (c == '\\')
					i++;
				else if (c == quote)
					quote = 0;
			} else if (c == '`' || c == '"')
				quote = c;
			else if (c == '(')
				return -1;
			else if (Character.isWhitespace(c))
				return i;
		}
		return -1;
	}

	private static String unquote(String field) {
		if (field.startsWith("`") || field.startsWith("\"")) {
			char quote = field.charAt(0);
			return field.substring(1, field.length() - 1).replace("\\" + quote, String.valueOf(quote)).replace("\\\\",
					"\\");
		}
		return field;
	}
}
