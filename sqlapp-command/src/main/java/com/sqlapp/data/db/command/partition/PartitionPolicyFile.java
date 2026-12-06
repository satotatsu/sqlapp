package com.sqlapp.data.db.command.partition;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.DateTimeException;
import java.time.Period;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.exceptions.CommandException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads partition maintenance policies from YAML.
 *
 * <pre>
 * policies:
 *   - id: events-monthly
 *     table: public.events
 *     interval: MONTH
 *     timeZone: Asia/Tokyo
 *     ahead: 3
 *     retention:
 *       months: 12
 * </pre>
 *
 * Unknown keys, values of the wrong type and missing values are errors; every
 * error is reported with its place, such as {@code policies[1].retention}.
 * Nothing is guessed.
 */
public final class PartitionPolicyFile {

	private static final Set<String> ROOT_KEYS = Set.of("policies");
	private static final Set<String> POLICY_KEYS = Set.of("id", "table", "interval", "timeZone", "ahead", "retention",
			"nameTemplate");
	private static final Set<String> RETENTION_KEYS = Set.of("days", "months");

	private static final YAMLMapper MAPPER = YAMLMapper.builder().build();

	private PartitionPolicyFile() {
	}

	/**
	 * @param file YAML file, in UTF-8
	 * @return the policies, in the order of the file
	 * @throws CommandException when the file cannot be read or has errors
	 */
	public static List<PartitionPolicy> read(File file) {
		try (InputStream input = Files.newInputStream(file.toPath());
				Reader reader = new java.io.InputStreamReader(input, StandardCharsets.UTF_8)) {
			return read(reader, file.getPath());
		} catch (IOException e) {
			throw new CommandException("Partition policy file cannot be read: " + file + ": " + e.getMessage(), e);
		}
	}

	/**
	 * @param yaml YAML text
	 * @return the policies, in the order of the text
	 * @throws CommandException when the text has errors
	 */
	public static List<PartitionPolicy> read(String yaml) {
		return read(new StringReader(yaml), "policy text");
	}

	private static List<PartitionPolicy> read(Reader reader, String source) {
		JsonNode root;
		try {
			root = MAPPER.readTree(reader);
		} catch (JacksonException e) {
			throw new CommandException(
					"Partition policy file is not valid YAML: " + source + ": " + e.getOriginalMessage(), e);
		}
		List<String> errors = new ArrayList<>();
		List<PartitionPolicy> policies = new ArrayList<>();
		if (root == null || root.isMissingNode() || root.isNull() || !root.isObject()) {
			errors.add("the file must have 'policies'");
		} else {
			unknownKeys(root, ROOT_KEYS, "", errors);
			JsonNode list = root.get("policies");
			if (list == null || !list.isArray() || list.isEmpty()) {
				errors.add("policies: a list with at least one policy is required");
			} else {
				for (int i = 0; i < list.size(); i++) {
					PartitionPolicy policy = policy(list.get(i), "policies[" + i + "]", errors);
					if (policy != null) {
						policies.add(policy);
					}
				}
			}
		}
		if (!errors.isEmpty()) {
			throw new CommandException("Partition policy file has errors: " + source + System.lineSeparator() + "  "
					+ String.join(System.lineSeparator() + "  ", errors));
		}
		return policies;
	}

	private static PartitionPolicy policy(JsonNode node, String path, List<String> errors) {
		if (node == null || !node.isObject()) {
			errors.add(path + ": a policy must be a mapping");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, POLICY_KEYS, path, errors);
		String id = text(node, "id", path, true, errors);
		String table = text(node, "table", path, true, errors);
		String schemaName = null;
		String tableName = table;
		if (table != null) {
			String[] parts = table.split("\\.", -1);
			if (parts.length > 2 || java.util.Arrays.stream(parts).anyMatch(String::isBlank)) {
				errors.add(path + ".table: use 'table' or 'schema.table': " + table);
			} else if (parts.length == 2) {
				schemaName = parts[0];
				tableName = parts[1];
			}
		}
		PartitionInterval interval = null;
		String intervalText = text(node, "interval", path, true, errors);
		if (intervalText != null) {
			try {
				interval = new PartitionInterval(PartitionInterval.Unit.valueOf(intervalText.toUpperCase(Locale.ROOT)));
			} catch (IllegalArgumentException e) {
				errors.add(path + ".interval: DAY or MONTH is supported: " + intervalText);
			}
		}
		ZoneId timeZone = null;
		String zoneText = text(node, "timeZone", path, true, errors);
		if (zoneText != null) {
			try {
				timeZone = ZoneId.of(zoneText);
			} catch (DateTimeException e) {
				errors.add(path + ".timeZone: unknown time zone: " + zoneText);
			}
		}
		Integer ahead = null;
		JsonNode aheadNode = node.get("ahead");
		if (aheadNode != null && !aheadNode.isNull()) {
			if (!aheadNode.isIntegralNumber() || !aheadNode.canConvertToInt() || aheadNode.asInt() < 0) {
				errors.add(path + ".ahead: a number of 0 or more is required: " + aheadNode);
			} else {
				ahead = aheadNode.asInt();
			}
		}
		Period retention = retention(node.get("retention"), path + ".retention", interval, errors);
		String nameTemplate = text(node, "nameTemplate", path, false, errors);
		if (errors.size() > before || interval == null || timeZone == null) {
			return null;
		}
		try {
			return new PartitionPolicy(id, schemaName, tableName, interval, timeZone, ahead, retention, nameTemplate);
		} catch (IllegalArgumentException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	private static Period retention(JsonNode node, String path, PartitionInterval interval, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject() || node.size() != 1) {
			errors.add(path + ": one of 'days' or 'months' is required");
			return null;
		}
		unknownKeys(node, RETENTION_KEYS, path, errors);
		String key = node.propertyNames().iterator().next();
		JsonNode value = node.get(key);
		if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() <= 0) {
			errors.add(path + "." + key + ": a number of 1 or more is required: " + value);
			return null;
		}
		String expected = interval == null ? null : interval.unit() == PartitionInterval.Unit.DAY ? "days" : "months";
		if (expected != null && !expected.equals(key)) {
			errors.add(path + ": a " + interval + " policy keeps its partitions in " + expected + ", not " + key);
			return null;
		}
		return "days".equals(key) ? Period.ofDays(value.asInt()) : Period.ofMonths(value.asInt());
	}

	private static String text(JsonNode node, String key, String path, boolean required, List<String> errors) {
		JsonNode value = node.get(key);
		if (value == null || value.isNull()) {
			if (required) {
				errors.add(path + "." + key + ": required");
			}
			return null;
		}
		if (!value.isString() || value.asString().isBlank()) {
			errors.add(path + "." + key + ": a text is required: " + value);
			return null;
		}
		return value.asString().trim();
	}

	private static void unknownKeys(JsonNode node, Set<String> keys, String path, List<String> errors) {
		for (Iterator<String> names = node.propertyNames().iterator(); names.hasNext();) {
			String name = names.next();
			if (!keys.contains(name)) {
				errors.add((path.isEmpty() ? "" : path + ".") + name + ": unknown key");
			}
		}
	}
}
