package com.sqlapp.data.db.partition;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maintenance policy of a table partitioned by RANGE on one date or date-time
 * column. The key column and its type come from the table; they are not set
 * here. The policy does not depend on a file format.
 *
 * @param id           stable identifier used in plans and reports
 * @param schemaName   schema of the partitioned table, or {@code null}
 * @param tableName    partitioned table
 * @param interval     length of one partition
 * @param timeZone     time zone that decides where days and months start and
 *                     which period is current. It is always given, so the
 *                     result does not depend on the machine that runs it.
 * @param ahead        number of periods to have after the current one;
 *                     {@code null} means 1
 * @param retention    how long partitions are kept, as a number of periods
 *                     counted back from the start of the current period: hours
 *                     for HOUR, days for DAY, months for MONTH, years for YEAR.
 *                     {@code null} means expired partitions are not looked for.
 *                     It does not allow any operation.
 * @param nameTemplate name of a new partition. {@code {table}} is the table
 *                     name and {@code {start:pattern}} the start of the period
 *                     formatted with a {@link DateTimeFormatter} pattern, for
 *                     example {@code {table}_p{start:yyyyMM}}. {@code null}
 *                     gives a default for the interval.
 * @param expiry       what to do with expired partitions, or {@code null} to
 *                     only report them. It needs a retention.
 * @param defaultPartition what to do with rows of a new partition in the
 *                     default partition, or {@code null}: such rows are then a
 *                     planning error
 * @param maxPartitions most periods to keep, {@code ahead + 1} plus the
 *                     retention; more stops the table. {@code null} leaves the
 *                     check to the warning of the dialect
 */
public record PartitionPolicy(String id, String schemaName, String tableName, PartitionInterval interval,
		ZoneId timeZone, Integer ahead, Integer retention, String nameTemplate, PartitionExpiry expiry,
		DefaultRowMovePolicy defaultPartition, Integer maxPartitions, String fileGroup) {

	/** Default of {@link #ahead()}. */
	public static final int DEFAULT_AHEAD = 1;

	private static final Pattern PLACEHOLDER = Pattern.compile("\\{(table|start:([^}]+))\\}");

	public PartitionPolicy {
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("Partition policy id is required");
		}
		if (tableName == null || tableName.isBlank()) {
			throw new IllegalArgumentException("Partition policy table is required: " + id);
		}
		Objects.requireNonNull(interval, "interval");
		Objects.requireNonNull(timeZone, "timeZone");
		if (ahead == null) {
			ahead = DEFAULT_AHEAD;
		}
		if (ahead < 0) {
			throw new IllegalArgumentException("ahead must be 0 or more: " + ahead);
		}
		if (retention != null) {
			interval.validateRetention(retention);
		}
		if (nameTemplate == null) {
			nameTemplate = switch (interval.unit()) {
			case HOUR -> "{table}_p{start:yyyyMMddHH}";
			case DAY -> "{table}_p{start:yyyyMMdd}";
			case MONTH -> "{table}_p{start:yyyyMM}";
			case YEAR -> "{table}_p{start:yyyy}";
			};
		}
		validateTemplate(nameTemplate);
		if (expiry != null && retention == null) {
			throw new IllegalArgumentException("An expiry operation needs a retention: " + id);
		}
		if (maxPartitions != null && maxPartitions < 1) {
			throw new IllegalArgumentException("maxPartitions must be 1 or more: " + maxPartitions);
		}
		if (fileGroup != null && fileGroup.isBlank()) {
			fileGroup = null;
		}
	}

	/**
	 * A policy without an explicit filegroup override.
	 */
	public PartitionPolicy(String id, String schemaName, String tableName, PartitionInterval interval,
			ZoneId timeZone, Integer ahead, Integer retention, String nameTemplate, PartitionExpiry expiry,
			DefaultRowMovePolicy defaultPartition, Integer maxPartitions) {
		this(id, schemaName, tableName, interval, timeZone, ahead, retention, nameTemplate, expiry, defaultPartition,
				maxPartitions, null);
	}

	/**
	 * A policy without a limit of its own on the number of partitions.
	 */
	public PartitionPolicy(String id, String schemaName, String tableName, PartitionInterval interval,
			ZoneId timeZone, Integer ahead, Integer retention, String nameTemplate, PartitionExpiry expiry,
			DefaultRowMovePolicy defaultPartition) {
		this(id, schemaName, tableName, interval, timeZone, ahead, retention, nameTemplate, expiry, defaultPartition,
				null);
	}

	/**
	 * @return the retention as text, such as {@code P12M}, or {@code null}
	 */
	public String retentionText() {
		return retention == null ? null : interval.retentionText(retention);
	}

	/**
	 * @return the number of periods to keep: {@code ahead + 1} plus the retention
	 */
	public long keptPeriods() {
		return ahead + 1L + (retention == null ? 0 : retention);
	}

	/**
	 * A policy that does not move rows out of the default partition.
	 */
	public PartitionPolicy(String id, String schemaName, String tableName, PartitionInterval interval,
			ZoneId timeZone, Integer ahead, Integer retention, String nameTemplate, PartitionExpiry expiry) {
		this(id, schemaName, tableName, interval, timeZone, ahead, retention, nameTemplate, expiry, null, null);
	}

	/**
	 * @return {@code true} when the policy moves rows out of the default partition
	 */
	public boolean movesDefaultRows() {
		return defaultPartition != null && defaultPartition.moveRows();
	}

	/**
	 * A policy that only reports expired partitions.
	 */
	public PartitionPolicy(String id, String schemaName, String tableName, PartitionInterval interval,
			ZoneId timeZone, Integer ahead, Integer retention, String nameTemplate) {
		this(id, schemaName, tableName, interval, timeZone, ahead, retention, nameTemplate, null, null, null);
	}

	private static void validateTemplate(String template) {
		Matcher matcher = PLACEHOLDER.matcher(template);
		boolean start = false;
		while (matcher.find()) {
			if (matcher.group(2) != null) {
				DateTimeFormatter.ofPattern(matcher.group(2));
				start = true;
			}
		}
		if (!start) {
			throw new IllegalArgumentException("Partition name template needs {start:pattern}: " + template);
		}
		String rest = PLACEHOLDER.matcher(template).replaceAll("");
		if (rest.contains("{") || rest.contains("}")) {
			throw new IllegalArgumentException("Unknown placeholder in partition name template: " + template);
		}
	}

	/**
	 * @param start start of the period, in local wall time of {@link #timeZone()}
	 * @return name of the partition of the period
	 */
	public String partitionName(LocalDateTime start) {
		Matcher matcher = PLACEHOLDER.matcher(nameTemplate);
		StringBuilder builder = new StringBuilder();
		while (matcher.find()) {
			String value = matcher.group(2) == null ? tableName
					: DateTimeFormatter.ofPattern(matcher.group(2)).format(start);
			matcher.appendReplacement(builder, Matcher.quoteReplacement(value));
		}
		matcher.appendTail(builder);
		return builder.toString();
	}
}
