package com.sqlapp.data.db.dialect.databricks.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Scalar envelopes and dispatch to bounded typed variant trees. */
final class DatabricksVariantScalar {
	private DatabricksVariantScalar() {
	}

	static final String SCHEMA = "STRUCT<type:STRING,value:STRING>";
	private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
	private static final Pattern DECIMAL = Pattern.compile("DECIMAL\\(([0-9]+),([0-9]+)\\)");

	static String prepare(Object input) {
		return prepare(input, DatabricksVariantLimits.DEFAULT);
	}

	static String prepare(Object input, DatabricksVariantLimits limits) {
		if (input == null)
			return null;
		if (!(input instanceof String text))
			throw new IllegalArgumentException("VARIANT requires typed JSON text with type/value fields");
		try {
			Object parsed = JSON.readValue(text, Object.class);
			if (!(parsed instanceof Map<?, ?> map) || !map.keySet().equals(Set.of("type", "value"))
					|| !(map.get("type") instanceof String name))
				throw new IllegalArgumentException("VARIANT requires exactly type/value fields");
			String type = name.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
			var decimal = DECIMAL.matcher(type);
			if (decimal.matches())
				type = "DECIMAL(" + Integer.parseInt(decimal.group(1)) + "," + Integer.parseInt(decimal.group(2)) + ")";
			if (type.equals("ARRAY") || type.equals("OBJECT"))
				return DatabricksVariantTree.prepare(map, limits);
			Object raw = map.get("value");
			if (type.equals("VOID")) {
				if (raw != null)
					throw new IllegalArgumentException("VARIANT null requires a null value field");
			} else if (!(raw instanceof String))
				throw new IllegalArgumentException("A non-null scalar VARIANT value must be a string");
			String value = raw == null ? null : normalize(type, (String) raw);
			Map<String, Object> result = new LinkedHashMap<>();
			result.put("type", type);
			result.put("value", value);
			return JSON.writeValueAsString(result);
		} catch (tools.jackson.core.JacksonException | java.time.DateTimeException ex) {
			throw new IllegalArgumentException("Invalid typed scalar VARIANT JSON", ex);
		}
	}

	private static String normalize(String type, String value) {
		return switch (type) {
		case "STRING" -> value;
		case "BIGINT", "TIMESTAMP" -> Long.toString(Long.parseLong(value));
		case "BOOLEAN" -> {
			if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false"))
				throw new IllegalArgumentException("Invalid VARIANT boolean");
			yield value.toLowerCase(Locale.ROOT);
		}
		case "DATE" -> LocalDate.parse(value).toString();
		case "TIMESTAMP_NTZ" -> {
			LocalDateTime date = LocalDateTime.parse(value.replace(' ', 'T'));
			if (date.getNano() % 1000 != 0)
				throw new ArithmeticException("VARIANT timestamp precision exceeds microseconds");
			yield date.toString();
		}
		case "BINARY" -> HexFormat.of().formatHex(HexFormat.of().parseHex(value));
		case "DOUBLE", "FLOAT" -> {
			double number = type.equals("FLOAT") ? Float.parseFloat(value) : Double.parseDouble(value);
			if (!Double.isFinite(number) && !Set.of("NaN", "Infinity", "+Infinity", "-Infinity").contains(value))
				throw new ArithmeticException("VARIANT floating value overflow");
			if (number == 0 && !value.equals("NaN") && new BigDecimal(value).signum() != 0)
				throw new ArithmeticException("VARIANT floating value underflow");
			yield type.equals("FLOAT") ? Float.toString((float) number) : Double.toString(number);
		}
		default -> {
			var match = DECIMAL.matcher(type);
			if (!match.matches())
				throw new UnsupportedOperationException("Scalar VARIANT transport does not support " + type);
			int precision = Integer.parseInt(match.group(1)), scale = Integer.parseInt(match.group(2));
			if (precision < 1 || precision > 38 || scale < 0 || scale > precision)
				throw new IllegalArgumentException("Invalid VARIANT decimal precision/scale");
			BigDecimal number = new BigDecimal(value).setScale(scale, RoundingMode.UNNECESSARY);
			if (number.precision() > precision)
				throw new ArithmeticException("VARIANT decimal precision overflow");
			yield number.toPlainString();
		}
		};
	}

	static String read(String expression) {
		return read(expression, DatabricksVariantLimits.DEFAULT);
	}

	static String read(String expression, DatabricksVariantLimits limits) {
		String root = "_sqlapp_variant_root";
		return "transform(array(" + expression + ")," + root + " -> CASE WHEN schema_of_variant(" + root
				+ ") LIKE 'ARRAY%' OR schema_of_variant(" + root + ") LIKE 'OBJECT%' THEN "
				+ DatabricksVariantTree.read(root, limits) + " ELSE " + readScalarOnly(root) + " END)[0]";
	}

	static String readScalarOnly(String expression) {
		String v = "_sqlapp_variant", schema = "schema_of_variant(" + v + ")";
		String value = "CASE WHEN is_variant_null(" + v + ") THEN NULL" + " WHEN " + schema
				+ " = 'TIMESTAMP' THEN CAST(unix_micros(CAST(" + v + " AS TIMESTAMP)) AS STRING)" + " WHEN " + schema
				+ " = 'BINARY' THEN hex(CAST(" + v + " AS BINARY))" + " WHEN " + schema
				+ " IN ('STRING','BIGINT','BOOLEAN','DATE','TIMESTAMP_NTZ','FLOAT','DOUBLE') OR " + schema
				+ " LIKE 'DECIMAL(%' THEN CAST(" + v + " AS STRING)"
				+ " ELSE raise_error('sqlapp VARIANT transport supports scalar values only') END";
		return "transform(array(" + expression + "), " + v + " -> CASE WHEN " + v + " IS NULL THEN NULL ELSE "
				+ "to_json(named_struct('type',CASE WHEN is_variant_null(" + v + ") THEN 'VOID' ELSE " + schema
				+ " END,'value'," + value + "),map('ignoreNullFields','false')) END)[0]";
	}

	static String write(String expression) {
		return write(expression, DatabricksVariantLimits.DEFAULT);
	}

	static String write(String expression, DatabricksVariantLimits limits) {
		return restore("from_json(" + expression + ", '" + SCHEMA + "', map('mode','FAILFAST'))", limits);
	}

	/**
	 * The parsed envelope is captured once so source JDBC parameters remain unique.
	 */
	static String restore(String expression) {
		return restore(expression, DatabricksVariantLimits.DEFAULT);
	}

	static String restore(String expression, DatabricksVariantLimits limits) {
		String root = "_sqlapp_variant_envelope";
		return "transform(array(" + expression + ")," + root + " -> CASE WHEN " + root
				+ ".`type` IN ('ARRAY','OBJECT') THEN " + DatabricksVariantTree.restore(root, limits) + " ELSE "
				+ restoreScalarOnly(root) + " END)[0]";
	}

	static String restoreScalarOnly(String expression) {
		String v = "_sqlapp_variant", type = v + ".`type`", value = v + ".`value`";
		StringBuilder body = new StringBuilder("CASE WHEN ").append(v).append(" IS NULL THEN CAST(NULL AS VARIANT)")
				.append(" WHEN ").append(type).append(" = 'VOID' THEN parse_json('null')");
		for (String scalar : new String[] { "STRING", "BIGINT", "BOOLEAN", "DATE", "TIMESTAMP_NTZ", "FLOAT", "DOUBLE" })
			body.append(" WHEN ").append(type).append(" = '").append(scalar).append("' THEN CAST(CAST(").append(value)
					.append(" AS ").append(scalar).append(") AS VARIANT)");
		body.append(" WHEN ").append(type).append(" = 'TIMESTAMP' THEN CAST(timestamp_micros(CAST(").append(value)
				.append(" AS BIGINT)) AS VARIANT) WHEN ").append(type).append(" = 'BINARY' THEN CAST(unhex(")
				.append(value).append(") AS VARIANT)");
		for (int scale = 0; scale <= 38; scale++)
			body.append(" WHEN ").append(type).append(" RLIKE ")
					.append(DatabricksJsonHandler.literal("^DECIMAL\\([0-9]+," + scale + "\\)$"))
					.append(" THEN CAST(CAST(").append(value).append(" AS DECIMAL(38,").append(scale)
					.append(")) AS VARIANT)");
		body.append(" ELSE raise_error('sqlapp VARIANT envelope has an unsupported scalar type') END");
		return "transform(array(" + expression + "), " + v + " -> " + body + ")[0]";
	}
}
