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

import com.sqlapp.data.db.partition.DefaultRowMovePolicy;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionExpiry;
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
 *     expiry:
 *       action: DETACH
 *       mode: NORMAL
 *       maxPerRun: 1
 *       finalizePending: false
 *     defaultPartition:
 *       moveRows: true
 *       maxRows: 100000
 * </pre>
 *
 * {@code expiry} needs {@code retention}; without it expired partitions are
 * only reported. {@code mode} is {@code NORMAL} or {@code CONCURRENTLY}
 * (PostgreSQL 14 or later, not with a default partition). With
 * {@code finalizePending: true} a concurrent detach that sqlapp started and
 * that was interrupted is finished first, when the apply allows
 * {@code FINALIZE} and its start record matches. {@code defaultPartition} moves
 * the rows of a new partition out of the default partition, at most
 * {@code maxRows} (required) for one partition, when the apply allows it.
 * {@code interval} is {@code HOUR}, {@code DAY}, {@code MONTH} or {@code YEAR};
 * a {@code YEAR} may start in another month with {@code yearStartMonth} (1 to
 * 12). {@code retention} is in {@code hours}, {@code days}, {@code months} or
 * {@code years}, the unit of the interval. {@code maxPartitions} stops a table
 * that keeps more periods.
 *
 * Unknown keys, values of the wrong type and missing values are errors; every
 * error is reported with its place, such as {@code policies[1].retention}.
 * Nothing is guessed.
 */
public final class PartitionPolicyFile {

	private static final Set<String> ROOT_KEYS = Set.of("policies");
	private static final Set<String> POLICY_KEYS = Set.of("id", "table", "interval", "yearStartMonth", "timeZone",
			"ahead", "retention", "maxPartitions", "nameTemplate", "fileGroup", "expiry", "defaultPartition");
	private static final Set<String> DEFAULT_PARTITION_KEYS = Set.of("moveRows", "maxRows");
	private static final Set<String> EXPIRY_KEYS = Set.of("action", "mode", "maxPerRun", "finalizePending", "archive",
			"drop");

	private static final Set<String> ARCHIVE_KEYS = Set.of("schema", "maxPerRun");

	private static final Set<String> DROP_KEYS = Set.of("after", "maxPerRun");
	private static final Set<String> RETENTION_KEYS = Set.of("hours", "days", "months", "years");

	/** Keys of the time after a detach before the drop. */
	private static final Set<String> AFTER_KEYS = Set.of("days", "months");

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
				errors.add(path + ".interval: HOUR, DAY, MONTH or YEAR is supported: " + intervalText);
			}
		}
		JsonNode startMonth = node.get("yearStartMonth");
		if (startMonth != null && !startMonth.isNull()) {
			if (!startMonth.isIntegralNumber() || !startMonth.canConvertToInt() || startMonth.asInt() < 1
					|| startMonth.asInt() > 12) {
				errors.add(path + ".yearStartMonth: a month of 1 to 12 is required: " + startMonth);
			} else if (interval != null && interval.unit() != PartitionInterval.Unit.YEAR) {
				errors.add(path + ".yearStartMonth: only a YEAR policy has a first month, not " + interval);
			} else if (interval != null) {
				interval = PartitionInterval.year(startMonth.asInt());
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
		Integer retention = retention(node.get("retention"), path + ".retention", interval, errors);
		Integer maxPartitions = null;
		JsonNode maxNode = node.get("maxPartitions");
		if (maxNode != null && !maxNode.isNull()) {
			if (!maxNode.isIntegralNumber() || !maxNode.canConvertToInt() || maxNode.asInt() < 1) {
				errors.add(path + ".maxPartitions: a number of 1 or more is required: " + maxNode);
			} else {
				maxPartitions = maxNode.asInt();
			}
		}
		String nameTemplate = text(node, "nameTemplate", path, false, errors);
		String fileGroup = text(node, "fileGroup", path, false, errors);
		PartitionExpiry expiry = expiry(node.get("expiry"), path + ".expiry", errors);
		if (expiry != null && retention == null && node.get("retention") == null) {
			errors.add(path + ".expiry: an expiry operation needs a retention");
		}
		DefaultRowMovePolicy defaultPartition = defaultPartition(node.get("defaultPartition"),
				path + ".defaultPartition", errors);
		if (errors.size() > before || interval == null || timeZone == null) {
			return null;
		}
		try {
			return new PartitionPolicy(id, schemaName, tableName, interval, timeZone, ahead, retention, nameTemplate,
					expiry, defaultPartition, maxPartitions, fileGroup);
		} catch (IllegalArgumentException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	private static PartitionExpiry expiry(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a map with 'action' and 'mode' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, EXPIRY_KEYS, path, errors);
		PartitionExpiry.Action action = enumValue(PartitionExpiry.Action.class,
				text(node, "action", path, true, errors), path + ".action", errors);
		PartitionExpiry.Mode mode = enumValue(PartitionExpiry.Mode.class, text(node, "mode", path, true, errors),
				path + ".mode", errors);
		Integer maxPerRun = maxPerRun(node, path, errors);
		PartitionExpiry.Archive archive = archive(node.get("archive"), path + ".archive", errors);
		PartitionExpiry.Drop drop = drop(node.get("drop"), path + ".drop", errors);
		boolean finalizePending = false;
		JsonNode finalize = node.get("finalizePending");
		if (finalize != null && !finalize.isNull()) {
			if (!finalize.isBoolean()) {
				errors.add(path + ".finalizePending: true or false is required: " + finalize);
			} else {
				finalizePending = finalize.asBoolean();
			}
		}
		if (action == PartitionExpiry.Action.FINALIZE) {
			errors.add(path + ".action: FINALIZE is allowed by the apply only; use finalizePending");
		} else if (action == PartitionExpiry.Action.ARCHIVE || action == PartitionExpiry.Action.DROP) {
			errors.add(path + ".action: " + action + " is allowed by the apply only; use expiry."
					+ action.name().toLowerCase(Locale.ROOT));
		}
		if (errors.size() > before) {
			return null;
		}
		try {
			return new PartitionExpiry(action, mode, maxPerRun, finalizePending, archive, drop);
		} catch (IllegalArgumentException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	private static DefaultRowMovePolicy defaultPartition(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a map with 'moveRows' and 'maxRows' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, DEFAULT_PARTITION_KEYS, path, errors);
		boolean moveRows = false;
		JsonNode move = node.get("moveRows");
		if (move == null || move.isNull()) {
			errors.add(path + ".moveRows: required");
		} else if (!move.isBoolean()) {
			errors.add(path + ".moveRows: true or false is required: " + move);
		} else {
			moveRows = move.asBoolean();
		}
		Long maxRows = null;
		JsonNode max = node.get("maxRows");
		if (max != null && !max.isNull()) {
			if (!max.isIntegralNumber() || !max.canConvertToLong() || max.asLong() < 1) {
				errors.add(path + ".maxRows: a number of 1 or more is required: " + max);
			} else {
				maxRows = max.asLong();
			}
		} else if (moveRows) {
			errors.add(path + ".maxRows: required with moveRows");
		}
		if (errors.size() > before) {
			return null;
		}
		try {
			return new DefaultRowMovePolicy(moveRows, maxRows);
		} catch (IllegalArgumentException e) {
			errors.add(path + ": " + e.getMessage());
			return null;
		}
	}

	private static Integer maxPerRun(JsonNode node, String path, List<String> errors) {
		JsonNode max = node.get("maxPerRun");
		if (max == null || max.isNull()) {
			return null;
		}
		if (!max.isIntegralNumber() || !max.canConvertToInt() || max.asInt() < 1) {
			errors.add(path + ".maxPerRun: a number of 1 or more is required: " + max);
			return null;
		}
		return max.asInt();
	}

	private static PartitionExpiry.Archive archive(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a map with 'schema' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, ARCHIVE_KEYS, path, errors);
		String schema = text(node, "schema", path, true, errors);
		Integer maxPerRun = maxPerRun(node, path, errors);
		if (errors.size() > before) {
			return null;
		}
		return new PartitionExpiry.Archive(schema, maxPerRun);
	}

	private static PartitionExpiry.Drop drop(JsonNode node, String path, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject()) {
			errors.add(path + ": a map with 'after' is required");
			return null;
		}
		int before = errors.size();
		unknownKeys(node, DROP_KEYS, path, errors);
		Period after = null;
		JsonNode afterNode = node.get("after");
		if (afterNode == null || afterNode.isNull()) {
			errors.add(path + ".after: required");
		} else {
			after = period(afterNode, path + ".after", errors);
		}
		Integer maxPerRun = maxPerRun(node, path, errors);
		if (errors.size() > before || after == null) {
			return null;
		}
		return new PartitionExpiry.Drop(after, maxPerRun);
	}

	/** One of {@code days} or {@code months}, a positive number. */
	private static Period period(JsonNode node, String path, List<String> errors) {
		if (!node.isObject() || node.size() != 1) {
			errors.add(path + ": one of 'days' or 'months' is required");
			return null;
		}
		unknownKeys(node, AFTER_KEYS, path, errors);
		String key = node.propertyNames().iterator().next();
		JsonNode value = node.get(key);
		if (!AFTER_KEYS.contains(key)) {
			return null;
		}
		if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() <= 0) {
			errors.add(path + "." + key + ": a number of 1 or more is required: " + value);
			return null;
		}
		return "days".equals(key) ? Period.ofDays(value.asInt()) : Period.ofMonths(value.asInt());
	}

	private static <E extends Enum<E>> E enumValue(Class<E> type, String text, String path, List<String> errors) {
		if (text == null) {
			return null;
		}
		for (E value : type.getEnumConstants()) {
			if (value.name().equals(text)) {
				return value;
			}
		}
		errors.add(path + ": one of " + java.util.Arrays.toString(type.getEnumConstants()) + " is required: " + text);
		return null;
	}

	private static Integer retention(JsonNode node, String path, PartitionInterval interval, List<String> errors) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (!node.isObject() || node.size() != 1) {
			errors.add(path + ": one of 'hours', 'days', 'months' or 'years' is required");
			return null;
		}
		unknownKeys(node, RETENTION_KEYS, path, errors);
		String key = node.propertyNames().iterator().next();
		JsonNode value = node.get(key);
		if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() <= 0) {
			errors.add(path + "." + key + ": a number of 1 or more is required: " + value);
			return null;
		}
		String expected = interval == null ? null : interval.retentionKey();
		if (expected != null && !expected.equals(key)) {
			errors.add(
					path + ": a " + interval.unit() + " policy keeps its partitions in " + expected + ", not " + key);
			return null;
		}
		return value.asInt();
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
