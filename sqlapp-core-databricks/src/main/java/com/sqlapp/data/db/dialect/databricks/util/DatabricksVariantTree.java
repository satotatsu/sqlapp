package com.sqlapp.data.db.dialect.databricks.util;

import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bounded typed variant trees, using public SQL casts rather than private
 * binary formats.
 */
final class DatabricksVariantTree {
	private DatabricksVariantTree() {
	}

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final String QUEUE = "ARRAY<STRUCT<path:ARRAY<STRING>,v:VARIANT>>";

	static String prepare(Map<?, ?> root, DatabricksVariantLimits limits) {
		return JSON.writeValueAsString(normalize(root, 0, new int[] { 0 }, limits));
	}

	private static Object normalize(Object input, int depth, int[] count, DatabricksVariantLimits limits) {
		if (depth > limits.maxDepth() || ++count[0] > limits.maxNodes())
			throw new IllegalArgumentException(
					"VARIANT tree exceeds " + limits.maxDepth() + " levels or " + limits.maxNodes() + " nodes");
		if (!(input instanceof Map<?, ?> map) || !map.keySet().equals(Set.of("type", "value"))
				|| !(map.get("type") instanceof String name))
			throw new IllegalArgumentException(
					"Each VARIANT tree node requires exactly type/value fields; use VOID for variant null");
		String type = name.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
		Object value;
		if (type.equals("ARRAY")) {
			if (!(map.get("value") instanceof List<?> list))
				throw new IllegalArgumentException("VARIANT ARRAY value must be an array of typed nodes");
			value = list.stream().map(child -> normalize(child, depth + 1, count, limits)).toList();
		} else if (type.equals("OBJECT")) {
			if (!(map.get("value") instanceof Map<?, ?> object))
				throw new IllegalArgumentException("VARIANT OBJECT value must be an object of typed nodes");
			Map<String, Object> fields = new TreeMap<>();
			object.forEach((key, child) -> {
				if (!(key instanceof String field))
					throw new IllegalArgumentException("VARIANT object keys must be strings");
				for (int i = 0; i < field.length(); i++) {
					char c = field.charAt(i);
					if (Character.isHighSurrogate(c)) {
						if (++i == field.length() || !Character.isLowSurrogate(field.charAt(i)))
							throw new IllegalArgumentException("Invalid Unicode object key");
					} else if (Character.isLowSurrogate(c))
						throw new IllegalArgumentException("Invalid Unicode object key");
				}
				fields.put(field, normalize(child, depth + 1, count, limits));
			});
			value = fields;
		} else {
			return JSON.readValue(DatabricksVariantScalar.prepare(JSON.writeValueAsString(map)), Object.class);
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("type", type);
		result.put("value", value);
		return result;
	}

	static String read(String expression, DatabricksVariantLimits limits) {
		return "to_json(" + assemble(expression, true, limits) + ")";
	}

	static String restore(String envelope, DatabricksVariantLimits limits) {
		String root = "to_variant_object(named_struct('type'," + envelope + ".`type`,'value',parse_json(" + envelope
				+ ".`value`)))";
		return assemble(root, false, limits);
	}

	private static String kind(String v, boolean reading) {
		return reading
				? "CASE WHEN schema_of_variant(" + v + ") LIKE 'ARRAY%' THEN 'ARRAY' WHEN schema_of_variant(" + v
						+ ") LIKE 'OBJECT%' THEN 'OBJECT' ELSE 'SCALAR' END"
				: "variant_get(" + v + ",'$.type','STRING')";
	}

	private static String payload(String v, boolean reading) {
		return reading ? v : "variant_get(" + v + ",'$.value','VARIANT')";
	}

	private static String children(String parent, boolean reading) {
		String v = parent + ".v", value = payload(v, reading), type = kind(v, reading);
		String path = parent + ".path";
		return "CASE WHEN (" + type + ") = 'ARRAY' THEN transform(CAST(" + value
				+ " AS ARRAY<VARIANT>),(_sqlapp_child,_sqlapp_index) -> " + "named_struct('path',concat(" + path
				+ ",array(CAST(_sqlapp_index AS STRING))),'v',coalesce(_sqlapp_child,parse_json('null'))))" + " WHEN ("
				+ type + ") = 'OBJECT' THEN transform(map_entries(CAST(" + value
				+ " AS MAP<STRING,VARIANT>)),_sqlapp_entry -> " + "named_struct('path',concat(" + path
				+ ",array(_sqlapp_entry.key)),'v',coalesce(_sqlapp_entry.value,parse_json('null'))))"
				+ " ELSE CAST(array() AS " + QUEUE + ") END";
	}

	private static String assemble(String root, boolean reading, DatabricksVariantLimits limits) {
		String seed = "CAST(array(named_struct('path',CAST(array() AS ARRAY<STRING>),'v'," + root + ")) AS " + QUEUE
				+ ")";
		String next = "concat(_sqlapp_queue,flatten(transform(filter(_sqlapp_queue,_sqlapp_parent -> size(_sqlapp_parent.path)=_sqlapp_depth-1),"
				+ "_sqlapp_parent -> " + children("_sqlapp_parent", reading) + ")))";
		String flat = "aggregate(sequence(1," + limits.maxDepth() + ")," + seed
				+ ",(_sqlapp_queue,_sqlapp_depth) -> transform(array(" + next
				+ "),_sqlapp_next -> CASE WHEN size(_sqlapp_next)>" + limits.maxNodes()
				+ " THEN raise_error('sqlapp VARIANT tree exceeds " + limits.maxNodes()
				+ " nodes') ELSE _sqlapp_next END)[0])";
		String node = "_sqlapp_node", state = "_sqlapp_done", value = payload(node + ".v", reading),
				type = kind(node + ".v", reading);
		String array = "CAST(transform(CAST(" + value
				+ " AS ARRAY<VARIANT>),(_sqlapp_child,_sqlapp_index) -> element_at(" + state + ",to_json(concat(" + node
				+ ".path,array(CAST(_sqlapp_index AS STRING)))))) AS VARIANT)";
		String keys = "map_keys(CAST(" + value + " AS MAP<STRING,VARIANT>))";
		String object = "to_variant_object(map_from_arrays(" + keys + ",transform(" + keys
				+ ",_sqlapp_key -> element_at(" + state + ",to_json(concat(" + node + ".path,array(_sqlapp_key)))))))";
		String scalar = reading ? "parse_json(" + DatabricksVariantScalar.readScalarOnly(node + ".v") + ")"
				: DatabricksVariantScalar.restoreScalarOnly("named_struct('type',variant_get(" + node
						+ ".v,'$.type','STRING'),'value',variant_get(" + node + ".v,'$.value','STRING'))");
		if (reading) {
			array = "to_variant_object(named_struct('type','ARRAY','value'," + array + "))";
			object = "to_variant_object(named_struct('type','OBJECT','value'," + object + "))";
		}
		String decoded = "CASE WHEN (" + type + ")='ARRAY' THEN " + array + " WHEN (" + type + ")='OBJECT' THEN "
				+ object + " ELSE " + scalar + " END";
		String sorted = "array_sort(_sqlapp_nodes,(_sqlapp_a,_sqlapp_b) -> CASE WHEN size(_sqlapp_a.path)>size(_sqlapp_b.path) THEN -1 "
				+ "WHEN size(_sqlapp_a.path)<size(_sqlapp_b.path) THEN 1 ELSE 0 END)";
		String assembled = "element_at(aggregate(" + sorted + ",CAST(map() AS MAP<STRING,VARIANT>),(" + state + ","
				+ node + ") -> map_concat(" + state + ",map(to_json(" + node + ".path)," + decoded + "))),'[]')";
		return "transform(array(" + flat
				+ "),_sqlapp_nodes -> CASE WHEN exists(_sqlapp_nodes,_sqlapp_parent -> size(_sqlapp_parent.path)="
				+ limits.maxDepth() + " AND size(" + children("_sqlapp_parent", reading)
				+ ")>0) THEN raise_error('sqlapp VARIANT tree exceeds " + limits.maxDepth() + " levels') ELSE "
				+ assembled + " END)[0]";
	}
}
