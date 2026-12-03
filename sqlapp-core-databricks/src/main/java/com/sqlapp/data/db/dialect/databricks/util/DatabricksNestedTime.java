package com.sqlapp.data.db.dialect.databricks.util;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.TypeStructure;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exact temporal/spatial/VARIANT JSON leaf validation and native SQL
 * conversion.
 */
final class DatabricksNestedTime {
	private DatabricksNestedTime() {
	}

	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, DeserializationFeature.USE_BIG_INTEGER_FOR_INTS,
					DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
	private static final java.util.regex.Pattern INTERVAL_LITERAL = java.util.regex.Pattern
			.compile("INTERVAL\\s+[+-]?'[^']*'\\s+(.+)", java.util.regex.Pattern.CASE_INSENSITIVE);
	private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSSSSS", Locale.ROOT);

	static void validateSchema(TypeStructure type) {
		switch (type.kind()) {
		case MAP -> {
			if (DatabricksTypes.containsVariant(type.keyType()) || DatabricksTypes.containsSpatial(type.keyType()))
				throw new UnsupportedOperationException(
						"Databricks MAP expressions reject keys containing VARIANT, GEOMETRY or GEOGRAPHY "
								+ "(INVALID_MAP_KEY_TYPE); schema metadata and CREATE DDL remain supported");
			if (temporal(type) && (type.keyType().kind() != TypeStructure.Kind.SCALAR
					|| !("STRING".equalsIgnoreCase(type.keyType().scalarName())
							|| DatabricksTypes.containsTime(type.keyType())
							|| DatabricksTypes.containsInterval(type.keyType()))))
				throw new UnsupportedOperationException("Typed JSON maps require STRING, TIME or INTERVAL keys");
			validateSchema(type.valueType());
		}
		case LIST -> validateSchema(type.elementType());
		case STRUCT -> type.fields().forEach(field -> validateSchema(field.type()));
		default -> {
		}
		}
	}

	static String prepare(String text, TypeStructure type) {
		return prepare(text, type, DatabricksVariantLimits.DEFAULT);
	}

	static String prepare(String text, TypeStructure type, DatabricksVariantLimits limits) {
		return prepare(text, type, false, limits);
	}

	static String prepareRead(String text, TypeStructure type) {
		return prepareRead(text, type, DatabricksVariantLimits.DEFAULT);
	}

	static String prepareRead(String text, TypeStructure type, DatabricksVariantLimits limits) {
		return prepare(text, type, true, limits);
	}

	private static String prepare(String text, TypeStructure type, boolean reading, DatabricksVariantLimits limits) {
		try {
			return JSON.writeValueAsString(normalize(JSON.readValue(text, Object.class), type, reading, limits));
		} catch (tools.jackson.core.JacksonException ex) {
			throw new IllegalArgumentException(
					"Nested typed values require a valid JSON document with unique field names", ex);
		}
	}

	private static Object normalize(Object value, TypeStructure type, boolean reading, DatabricksVariantLimits limits) {
		if (value == null || !temporal(type))
			return value;
		return switch (type.kind()) {
		case SCALAR -> {
			if (DatabricksTypes.containsVariant(type)) {
				if (!(value instanceof Map<?, ?>) && !(reading && value instanceof String))
					throw new IllegalArgumentException("Nested VARIANT values require typed envelope objects");
				String envelope = value instanceof String text ? text : JSON.writeValueAsString(value);
				yield JSON.readValue(DatabricksVariantScalar.prepare(envelope, limits), Object.class);
			}
			if (DatabricksTypes.containsSpatial(type)) {
				if (!(value instanceof String text))
					throw new IllegalArgumentException("JSON spatial values require hexadecimal EWKB/WKB strings");
				Column column = DatabricksSpatialHandler.nestedColumn(type.scalarName());
				byte[] bytes = java.util.HexFormat.of().parseHex(text);
				new DatabricksSpatialHandler(column.getDataType() == com.sqlapp.data.db.datatype.DataType.GEOGRAPHY)
						.exact(bytes, column);
				yield java.util.HexFormat.of().formatHex(bytes);
			}
			var interval = DatabricksIntervalHandler.type(type.scalarName());
			if (interval != null) {
				if (!(value instanceof String text))
					throw new IllegalArgumentException("JSON INTERVAL values must be strings");
				Object input = text;
				var literal = INTERVAL_LITERAL.matcher(text.strip());
				if (literal.matches()) {
					var sourceType = DatabricksIntervalHandler.type("INTERVAL " + literal.group(1));
					if (sourceType == null)
						throw new IllegalArgumentException("Invalid INTERVAL qualifier");
					input = new DatabricksIntervalHandler(sourceType)
							.prepareInterval(text, new Column().setDataType(sourceType)).value();
				}
				var exact = new DatabricksIntervalHandler(interval)
						.prepareInterval(input, new Column().setDataType(interval)).value();
				var wide = interval.name().matches("INTERVAL_(?:YEAR|MONTH|YEAR_TO_MONTH)")
						? com.sqlapp.data.db.datatype.DataType.INTERVAL_MONTH
						: com.sqlapp.data.db.datatype.DataType.INTERVAL_DAY_TO_SECOND;
				yield new DatabricksIntervalHandler(wide).literal(exact, new Column().setDataType(wide));
			}
			if (!(value instanceof String))
				throw new IllegalArgumentException("JSON TIME values must be strings");
			String name = type.scalarName().replaceAll("\\s", "");
			int open = name.indexOf('(');
			int precision = open < 0 ? 6 : Integer.parseInt(name.substring(open + 1, name.length() - 1));
			String exact = DatabricksTimeHandler.encode(value, new Column().setLength(precision));
			yield LocalTime.parse(exact).format(FORMAT);
		}
		case LIST -> {
			if (!(value instanceof List<?> list))
				throw new IllegalArgumentException("Expected a JSON array for typed elements");
			List<Object> result = new ArrayList<>(list.size());
			for (Object item : list)
				result.add(normalize(item, type.elementType(), reading, limits));
			yield result;
		}
		case STRUCT -> {
			if (!(value instanceof Map<?, ?> map))
				throw new IllegalArgumentException("Expected a JSON object for typed fields");
			Map<String, Object> result = object(map);
			for (var field : type.fields())
				if (result.containsKey(field.name()))
					result.put(field.name(), normalize(result.get(field.name()), field.type(), reading, limits));
			yield result;
		}
		case MAP -> {
			if (!(value instanceof Map<?, ?> map))
				throw new IllegalArgumentException("Expected a JSON object for typed map values");
			Map<String, Object> result = new LinkedHashMap<>();
			for (var entry : map.entrySet()) {
				String key = DatabricksTypes.containsTime(type.keyType())
						|| DatabricksTypes.containsInterval(type.keyType())
								? (String) normalize(entry.getKey(), type.keyType(), reading, limits)
								: (String) entry.getKey();
				if (result.containsKey(key))
					throw new IllegalArgumentException("Duplicate temporal map key after normalization: " + key);
				result.put(key, normalize(entry.getValue(), type.valueType(), reading, limits));
			}
			yield result;
		}
		default -> throw new UnsupportedOperationException("Unsupported typed container: " + type.kind());
		};
	}

	private static boolean temporal(TypeStructure type) {
		return DatabricksTypes.containsTime(type) || DatabricksTypes.containsInterval(type)
				|| DatabricksTypes.containsSpatial(type) || DatabricksTypes.containsVariant(type);
	}

	private static Map<String, Object> object(Map<?, ?> map) {
		Map<String, Object> result = new LinkedHashMap<>();
		map.forEach((key, value) -> result.put((String) key, value));
		return result;
	}

	static boolean hasConvertedMapKey(TypeStructure type) {
		return switch (type.kind()) {
		case MAP -> DatabricksTypes.containsTime(type.keyType()) || DatabricksTypes.containsInterval(type.keyType())
				|| hasConvertedMapKey(type.valueType());
		case LIST -> hasConvertedMapKey(type.elementType());
		case STRUCT -> type.fields().stream().anyMatch(f -> hasConvertedMapKey(f.type()));
		default -> false;
		};
	}

	static boolean requiresConversion(TypeStructure type) {
		return hasConvertedMapKey(type) || DatabricksTypes.containsInterval(type)
				|| DatabricksTypes.containsSpatial(type) || DatabricksTypes.containsVariant(type);
	}

	static TypeStructure jsonType(TypeStructure type) {
		return switch (type.kind()) {
		case SCALAR -> DatabricksTypes.containsInterval(type) || DatabricksTypes.containsSpatial(type)
				|| DatabricksTypes.containsVariant(type) ? TypeStructure.scalar("STRING") : type;
		case MAP -> TypeStructure
				.map(DatabricksTypes.containsTime(type.keyType()) || DatabricksTypes.containsInterval(type.keyType())
						? TypeStructure.scalar("STRING")
						: type.keyType(), jsonType(type.valueType()));
		case LIST -> TypeStructure.list(jsonType(type.elementType()));
		case STRUCT -> TypeStructure.struct(type.fields().stream()
				.map(f -> new TypeStructure.Field(f.name(), jsonType(f.type()), f.nullable())).toList());
		default -> type;
		};
	}

	/** Capture the input once so a JDBC parameter is never repeated. */
	static String convert(String expression, TypeStructure type, boolean reading) {
		return convert(expression, type, reading, DatabricksVariantLimits.DEFAULT);
	}

	static String convert(String expression, TypeStructure type, boolean reading, DatabricksVariantLimits limits) {
		if (!requiresConversion(type))
			return expression;
		return "transform(array(" + expression + "), _sqlapp_t0 -> "
				+ convert("_sqlapp_t0", type, reading, new int[] { 1 }, limits) + ")[0]";
	}

	private static String convert(String expression, TypeStructure type, boolean reading, int[] sequence,
			DatabricksVariantLimits limits) {
		if (!requiresConversion(type))
			return expression;
		String variable = "_sqlapp_t" + sequence[0]++;
		return switch (type.kind()) {
		case SCALAR -> {
			if (DatabricksTypes.containsVariant(type))
				yield reading ? DatabricksVariantScalar.read(expression, limits)
						: DatabricksVariantScalar.write(expression, limits);
			if (DatabricksTypes.containsSpatial(type)) {
				Column column = DatabricksSpatialHandler.nestedColumn(type.scalarName());
				var handler = new DatabricksSpatialHandler(
						column.getDataType() == com.sqlapp.data.db.datatype.DataType.GEOGRAPHY);
				yield reading ? handler.readExpression(expression, column)
						: handler.writeExpression(expression, column);
			}
			var interval = DatabricksIntervalHandler.type(type.scalarName());
			yield reading ? "CAST(" + expression + " AS STRING)"
					: new DatabricksIntervalHandler(interval).writeExpression(expression,
							new Column().setDataType(interval));
		}
		case LIST -> "transform(" + expression + ", " + variable + " -> "
				+ convert(variable, type.elementType(), reading, sequence, limits) + ")";
		case MAP -> {
			String result = expression;
			if (requiresConversion(type.valueType()))
				result = "transform_values(" + result + ", (" + variable + "k, " + variable + "v) -> "
						+ convert(variable + "v", type.valueType(), reading, sequence, limits) + ")";
			if (DatabricksTypes.containsTime(type.keyType()))
				result = "transform_keys(" + result + ", (" + variable + "k, " + variable + "v) -> CAST(" + variable
						+ "k AS " + (reading ? "STRING" : DatabricksTypes.render(type.keyType())) + "))";
			else if (DatabricksTypes.containsInterval(type.keyType()))
				result = "transform_keys(" + result + ", (" + variable + "k, " + variable + "v) -> "
						+ convert(variable + "k", type.keyType(), reading, sequence, limits) + ")";
			yield result;
		}
		case STRUCT -> {
			List<String> fields = new ArrayList<>();
			for (var field : type.fields()) {
				fields.add(DatabricksJsonHandler.literal(field.name()));
				fields.add(convert(expression + ".`" + field.name().replace("`", "``") + "`", field.type(), reading,
						sequence, limits));
			}
			yield "CASE WHEN " + expression + " IS NULL THEN NULL ELSE named_struct(" + String.join(", ", fields)
					+ ") END";
		}
		default -> expression;
		};
	}
}
