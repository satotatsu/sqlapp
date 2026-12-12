package com.sqlapp.data.db.partition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Severity;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.Table;

/**
 * Plans the maintenance of a table partitioned by RANGE on one date or
 * date-time column. It only reads; it applies nothing.
 * <p>
 * Every decision comes from the database state and the time given, so the same
 * input gives the same plan. Partitions are planned for the current period and
 * {@link PartitionPolicy#ahead()} periods after it; missing past periods are
 * not filled.
 * </p>
 * <ul>
 * <li>An existing partition with the same bound, whatever its name, holds the
 * period.</li>
 * <li>An existing partition that holds more than one period is reported as a
 * layout difference; it is not split.</li>
 * <li>When a period overlaps part of an existing partition, or a bound cannot
 * be read, the whole table is stopped: nothing is created and no expired
 * partition is listed.</li>
 * <li>For a key with a time zone, a period boundary that does not exist or
 * exists twice in local time is an error; it is not adjusted.</li>
 * </ul>
 */
public class PartitionPlanner {

	private final PartitionValueParser parser;

	public PartitionPlanner() {
		this(StrictPartitionValueParser.getInstance());
	}

	/**
	 * @param parser reads the bound literals of existing partitions
	 */
	public PartitionPlanner(PartitionValueParser parser) {
		this.parser = Objects.requireNonNull(parser, "parser");
	}

	/**
	 * @param policy          policy
	 * @param parent          partitioned table, with its columns and partitioning
	 * @param partitions      existing partitions of {@code parent}
	 * @param otherTableNames names of other tables in the schema of new partitions,
	 *                        to find name collisions
	 * @param ddlFactory      SQL factory of the dialect, or {@code null} when the
	 *                        dialect does not support partition maintenance
	 * @param identifierLimit identifier length limit of the database, or
	 *                        {@code null} when it is not known
	 * @param now             current time
	 * @return the plan
	 */
	public PartitionPlan plan(PartitionPolicy policy, Table parent, List<ExistingPartition> partitions,
			Collection<String> otherTableNames, PartitionDdlFactory ddlFactory, IdentifierLimit identifierLimit,
			Instant now) {
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(parent, "parent");
		Objects.requireNonNull(now, "now");
		List<ExistingPartition> sorted = new ArrayList<>(partitions == null ? List.of() : partitions);
		sorted.sort(Comparator.comparing((ExistingPartition p) -> String.valueOf(p.schemaName()))
				.thenComparing(ExistingPartition::name));
		LocalDateTime current = policy.interval().floor(LocalDateTime.ofInstant(now, policy.timeZone()));
		List<PartitionPlanIssue> issues = new ArrayList<>();
		Column keyColumn = keyColumn(parent, issues);
		Class<?> keyClass = keyColumn == null ? null : PartitionKeyTypes.valueClassOf(keyColumn.getDataType());
		if (keyColumn != null && !isDateTime(keyClass)) {
			issues.add(error(Code.UNSUPPORTED_KEY, null, null, "The partition key must be a date or date-time column: "
					+ keyColumn.getName() + " " + keyColumn.getDataType()));
			keyClass = null;
		}
		String keyName = keyColumn == null ? null : keyColumn.getName();
		if (keyClass == null) {
			return new PartitionPlan(policy, now, current, keyName, null, true, List.of(), null, List.of(), List.of(),
					0, issues, List.of());
		}
		List<ExistingPartition> ranges = new ArrayList<>();
		boolean hasDefault = false;
		boolean stopped = false;
		for (ExistingPartition partition : sorted) {
			PartitionBound bound = partition.bound();
			switch (bound.type()) {
			case DEFAULT -> hasDefault = true;
			case RANGE -> {
				try {
					ranges.add(new ExistingPartition(partition.schemaName(), partition.name(),
							bound.toTyped(List.of(keyClass), parser), partition.kind(), partition.detachPending()));
				} catch (IllegalArgumentException e) {
					stopped = true;
					issues.add(error(Code.UNREADABLE_BOUND, partition.name(), null, e.getMessage()));
				}
			}
			default -> {
				stopped = true;
				issues.add(error(Code.UNREADABLE_BOUND, partition.name(), null,
						"Unexpected partition bound: " + bound.expression()));
			}
			}
		}
		// periods and their bounds
		List<PlannedPeriod> periods = new ArrayList<>();
		for (int i = 0; i <= policy.ahead(); i++) {
			LocalDateTime start = policy.interval().plus(current, i);
			LocalDateTime end = policy.interval().plus(current, i + 1);
			PartitionBoundValue lower = value(start, keyClass, policy);
			PartitionBoundValue upper = value(end, keyClass, policy);
			String name = policy.partitionName(start);
			if (lower == null || upper == null) {
				issues.add(error(Code.LOCAL_TIME_NOT_UNIQUE, name, start,
						"A boundary of the period from " + start + " does not exist or exists twice in "
								+ policy.timeZone() + ": " + (lower == null ? start : end)));
				continue;
			}
			periods.add(new PlannedPeriod(start, name, PartitionBound.range(List.of(lower), List.of(upper), null)));
		}
		if (!stopped) {
			for (PlannedPeriod period : periods) {
				for (ExistingPartition existing : ranges) {
					if (existing.bound().overlaps(period.bound) && !holds(existing.bound(), period.bound)) {
						stopped = true;
						issues.add(error(Code.OVERLAPPING_PARTITION, period.name, period.start,
								"The period from " + period.start + " overlaps part of the partition " + existing.name()
										+ ": " + existing.bound().expression()));
					}
				}
			}
		}
		if (stopped) {
			return new PartitionPlan(policy, now, current, keyName, keyClass, true, List.of(), null, List.of(),
					List.of(), 0, issues, List.of());
		}
		List<PlannedPartition> creates = creates(policy, parent, periods, ranges, hasDefault, sorted, otherTableNames,
				ddlFactory, identifierLimit, issues);
		PartitionBoundValue retentionBoundary = null;
		List<PlannedPartition> expired = List.of();
		if (policy.retention() != null) {
			LocalDateTime cutoff = current.minus(policy.retention());
			retentionBoundary = value(cutoff, keyClass, policy);
			if (retentionBoundary == null) {
				issues.add(error(Code.LOCAL_TIME_NOT_UNIQUE, null, cutoff, "The retention boundary " + cutoff
						+ " does not exist or exists twice in " + policy.timeZone()));
			} else {
				expired = expired(retentionBoundary, ranges);
			}
		}
		Map<String, ExistingPartition.Kind> kinds = new HashMap<>();
		for (ExistingPartition range : ranges) {
			kinds.put(PartitionMaintenance.qualified(range.schemaName(), range.name()), range.kind());
		}
		List<PlannedPartition> finalizes = finalizes(policy, parent, ranges, ddlFactory, issues);
		Set<String> pending = new HashSet<>();
		ranges.stream().filter(ExistingPartition::detachPending)
				.forEach(p -> pending.add(PartitionMaintenance.qualified(p.schemaName(), p.name())));
		List<PlannedPartition> detaches = new ArrayList<>();
		int deferred = detaches(policy, parent, expired, kinds, pending, finalizes.size(), hasDefault, ddlFactory,
				detaches, issues);
		return new PartitionPlan(policy, now, current, keyName, keyClass, false, creates, retentionBoundary, expired,
				detaches, deferred, issues, finalizes);
	}

	/**
	 * Plans the finish of pending detaches when the policy asks for it; otherwise
	 * reports them. Whether sqlapp started a pending detach is checked against its
	 * records when the plan is applied.
	 */
	private static List<PlannedPartition> finalizes(PartitionPolicy policy, Table parent,
			List<ExistingPartition> ranges, PartitionDdlFactory ddlFactory, List<PartitionPlanIssue> issues) {
		List<ExistingPartition> pending = ranges.stream().filter(ExistingPartition::detachPending).toList();
		if (pending.isEmpty()) {
			return List.of();
		}
		PartitionExpiry expiry = policy.expiry();
		if (expiry == null || !expiry.finalizePending()) {
			for (ExistingPartition partition : pending) {
				issues.add(new PartitionPlanIssue(Severity.WARNING, Code.DETACH_PENDING, partition.name(), null,
						"A concurrent detach of " + partition.name()
								+ " is pending; no partition is detached until it is finished with DETACH PARTITION ... FINALIZE"));
			}
			return List.of();
		}
		boolean supported = ddlFactory != null
				&& ddlFactory.supportedOperations().contains(PartitionOperation.DETACH_CONCURRENTLY);
		List<PlannedPartition> result = new ArrayList<>();
		for (ExistingPartition partition : pending) {
			List<SqlOperation> sql = List.of();
			if (supported) {
				Table table = new Table(partition.name());
				table.setSchemaName(partition.schemaName());
				sql = ddlFactory.detachPartition(parent, table, PartitionDdlFactory.DetachMode.FINALIZE);
			}
			result.add(new PlannedPartition(partition.schemaName(), partition.name(), partition.bound(), null, sql,
					ddlFactory == null || !ddlFactory.requiresNoTransaction(PartitionDdlFactory.DetachMode.FINALIZE),
					List.of(PartitionPrecondition.unconfirmed(
							"A start record of a concurrent detach by sqlapp matches the database, the table, the partition and its bound; checked when applied."))));
		}
		if (!supported) {
			issues.add(error(Code.UNSUPPORTED_OPERATION, null, null,
					"The database cannot finish pending detaches; the partitions are listed but cannot be applied."));
		}
		return result;
	}

	/**
	 * Chooses the expired partitions to detach in this run: oldest upper bound
	 * first, then schema and name, at most {@link PartitionExpiry#maxPerRun()}. A
	 * partition whose lower bound is MINVALUE is left to be handled by hand.
	 *
	 * @return number of partitions left for later runs by the limit
	 */
	private static int detaches(PartitionPolicy policy, Table parent, List<PlannedPartition> expired,
			Map<String, ExistingPartition.Kind> kinds, Set<String> pending, int finalizing, boolean hasDefault,
			PartitionDdlFactory ddlFactory, List<PlannedPartition> result, List<PartitionPlanIssue> issues) {
		PartitionExpiry expiry = policy.expiry();
		if (expiry == null || expired.isEmpty()) {
			return 0;
		}
		List<PlannedPartition> candidates = new ArrayList<>();
		for (PlannedPartition partition : expired) {
			if (pending.contains(PartitionMaintenance.qualified(partition.schemaName(), partition.name()))) {
				continue;
			}
			if (partition.bound().lower().get(0).kind() == PartitionBoundValue.Kind.MINVALUE) {
				issues.add(new PartitionPlanIssue(Severity.WARNING, Code.EXPIRED_NOT_AUTOMATIC, partition.name(), null,
						"The expired partition " + partition.name()
								+ " has no lower bound (MINVALUE) and holds every older value; it is not detached automatically"));
				continue;
			}
			ExistingPartition.Kind kind = kinds.getOrDefault(
					PartitionMaintenance.qualified(partition.schemaName(), partition.name()),
					ExistingPartition.Kind.TABLE);
			if (kind != ExistingPartition.Kind.TABLE) {
				issues.add(new PartitionPlanIssue(Severity.WARNING, Code.EXPIRED_NOT_AUTOMATIC, partition.name(), null,
						"The expired partition " + partition.name() + " is a " + kind
								+ ", not an ordinary table; it is not detached automatically"));
				continue;
			}
			candidates.add(partition);
		}
		candidates.sort(Comparator.comparing((PlannedPartition p) -> p.bound().upper(), PartitionBound::compareRow)
				.thenComparing(p -> String.valueOf(p.schemaName())).thenComparing(PlannedPartition::name));
		PartitionDdlFactory.DetachMode mode = expiry.detachMode();
		PartitionOperation operation = mode == PartitionDdlFactory.DetachMode.CONCURRENTLY
				? PartitionOperation.DETACH_CONCURRENTLY
				: PartitionOperation.DETACH;
		boolean supported = ddlFactory != null && ddlFactory.supportedOperations().contains(operation);
		// a pending detach that is not finished blocks new detaches; one that is
		// finished counts
		int allowed = !pending.isEmpty() && finalizing == 0 ? 0 : Math.max(0, expiry.maxPerRun() - finalizing);
		int limit = Math.min(allowed, candidates.size());
		for (PlannedPartition candidate : candidates.subList(0, limit)) {
			List<SqlOperation> sql = List.of();
			if (supported) {
				Table partition = new Table(candidate.name());
				partition.setSchemaName(candidate.schemaName());
				sql = ddlFactory.detachPartition(parent, partition, mode);
			}
			result.add(new PlannedPartition(candidate.schemaName(), candidate.name(), candidate.bound(), null, sql,
					ddlFactory == null || !ddlFactory.requiresNoTransaction(mode),
					List.of(PartitionPrecondition.enforcedByDdl(
							"Foreign keys that reference the table allow the detach; the detach takes a SHARE lock on the referencing tables."))));
		}
		if (!supported && !result.isEmpty()) {
			issues.add(error(Code.UNSUPPORTED_OPERATION, null, null, mode == PartitionDdlFactory.DetachMode.CONCURRENTLY
					? "The database cannot detach partitions concurrently (PostgreSQL 14 or later is needed); the partitions are listed but cannot be applied."
					: "The dialect cannot detach partitions; the partitions are listed but cannot be applied."));
		}
		if (hasDefault && mode == PartitionDdlFactory.DetachMode.CONCURRENTLY && !result.isEmpty()) {
			issues.add(error(Code.CONCURRENT_DETACH_WITH_DEFAULT, null, null,
					"The table has a default partition, so partitions cannot be detached concurrently; this version does not fall back to a normal detach."));
		}
		return candidates.size() - limit;
	}

	private record PlannedPeriod(LocalDateTime start, String name, PartitionBound bound) {
	}

	private static boolean holds(PartitionBound outer, PartitionBound inner) {
		return PartitionBound.compareRow(outer.lower(), inner.lower()) <= 0
				&& PartitionBound.compareRow(inner.upper(), outer.upper()) <= 0;
	}

	private static boolean sameBound(PartitionBound a, PartitionBound b) {
		return PartitionBound.compareRow(a.lower(), b.lower()) == 0
				&& PartitionBound.compareRow(a.upper(), b.upper()) == 0;
	}

	private List<PlannedPartition> creates(PartitionPolicy policy, Table parent, List<PlannedPeriod> periods,
			List<ExistingPartition> ranges, boolean hasDefault, List<ExistingPartition> all,
			Collection<String> otherTableNames, PartitionDdlFactory ddlFactory, IdentifierLimit identifierLimit,
			List<PartitionPlanIssue> issues) {
		Set<String> usedNames = new HashSet<>();
		all.forEach(p -> usedNames.add(p.name()));
		if (otherTableNames != null) {
			usedNames.addAll(otherTableNames);
		}
		String schemaName = policy.schemaName() != null ? policy.schemaName() : parent.getSchemaName();
		List<PartitionPrecondition> preconditions = new ArrayList<>();
		if (hasDefault) {
			issues.add(new PartitionPlanIssue(Severity.WARNING, Code.DEFAULT_PARTITION_PRESENT, null, null,
					"A default partition exists: adding a partition scans the default partition while it holds the lock on the parent, "
							+ "and fails when the default partition has rows of the new range. A large default partition keeps the lock long."));
			preconditions.add(PartitionPrecondition
					.enforcedByDdl("The default partition has no rows in the range of the new partition."));
		}
		boolean limitKnown = identifierLimit != null;
		boolean lengthUnknown = false;
		boolean supported = ddlFactory != null
				&& ddlFactory.supportedOperations().contains(PartitionOperation.CREATE_RANGE);
		Set<String> reportedHolders = new LinkedHashSet<>();
		List<PlannedPartition> result = new ArrayList<>();
		for (PlannedPeriod period : periods) {
			ExistingPartition holder = ranges.stream().filter(e -> holds(e.bound(), period.bound)).findFirst()
					.orElse(null);
			if (holder != null) {
				if (!sameBound(holder.bound(), period.bound) && reportedHolders.add(holder.name())) {
					boolean unbounded = holder.bound().upper().get(0).kind() == PartitionBoundValue.Kind.MAXVALUE;
					issues.add(new PartitionPlanIssue(Severity.WARNING,
							unbounded ? Code.COVERED_BY_UNBOUNDED_PARTITION : Code.COVERED_BY_LARGER_PARTITION,
							holder.name(), period.start,
							"The partition " + holder.name() + " holds the period from " + period.start
									+ " and is larger than one " + policy.interval() + ": "
									+ holder.bound().expression()));
				}
				continue;
			}
			if (usedNames.contains(period.name)) {
				issues.add(error(Code.NAME_IN_USE, period.name, period.start,
						"The name of the new partition is used by another table: " + period.name));
				continue;
			}
			IdentifierLimit.Result length = limitKnown ? identifierLimit.check(period.name)
					: IdentifierLimit.Result.UNKNOWN;
			if (length == IdentifierLimit.Result.TOO_LONG) {
				issues.add(error(Code.NAME_TOO_LONG, period.name, period.start,
						"The name of the new partition is longer than " + identifierLimit.describe() + ": "
								+ period.name));
				continue;
			}
			List<PartitionPrecondition> conditions = new ArrayList<>(preconditions);
			if (length == IdentifierLimit.Result.UNKNOWN) {
				lengthUnknown = true;
				conditions.add(PartitionPrecondition
						.unconfirmed("The name fits the identifier length limit of the database: " + period.name));
			}
			usedNames.add(period.name);
			List<SqlOperation> sql = List.of();
			if (supported) {
				Table partition = new Table(period.name);
				partition.setSchemaName(schemaName);
				try {
					sql = ddlFactory.createPartition(parent, partition, period.bound);
				} catch (IllegalArgumentException e) {
					issues.add(error(Code.UNSUPPORTED_OPERATION, period.name, period.start, e.getMessage()));
					continue;
				}
			}
			result.add(new PlannedPartition(schemaName, period.name, period.bound, period.start, sql,
					ddlFactory == null || ddlFactory.isCreateTransactional(), conditions));
		}
		if (lengthUnknown) {
			issues.add(new PartitionPlanIssue(Severity.WARNING, Code.IDENTIFIER_LIMIT_UNKNOWN, null, null,
					"The identifier length limit of the database is not known; names of new partitions are not checked."));
		}
		if (!supported && !result.isEmpty()) {
			issues.add(error(Code.UNSUPPORTED_OPERATION, null, null,
					"The dialect cannot create RANGE partitions; the partitions are listed but cannot be applied."));
		}
		return result;
	}

	private static List<PlannedPartition> expired(PartitionBoundValue cutoff, List<ExistingPartition> ranges) {
		List<PlannedPartition> result = new ArrayList<>();
		for (ExistingPartition existing : ranges) {
			PartitionBoundValue upper = existing.bound().upper().get(0);
			if (upper.kind() == PartitionBoundValue.Kind.VALUE && upper.compareTo(cutoff) <= 0) {
				result.add(new PlannedPartition(existing.schemaName(), existing.name(), existing.bound(), null,
						List.of(), true, List.of()));
			}
		}
		return result;
	}

	/**
	 * @return the bound value of a local time, or {@code null} when the local time
	 *         does not exist or exists twice in the policy time zone and the key
	 *         has a time zone
	 */
	private static PartitionBoundValue value(LocalDateTime time, Class<?> keyClass, PartitionPolicy policy) {
		Object value;
		if (keyClass == LocalDate.class) {
			value = time.toLocalDate();
		} else if (keyClass == LocalDateTime.class) {
			value = time;
		} else {
			List<ZoneOffset> offsets = policy.timeZone().getRules().getValidOffsets(time);
			if (offsets.size() != 1) {
				return null;
			}
			value = OffsetDateTime.of(time, offsets.get(0));
		}
		return PartitionBoundValue.of(value.toString(), value);
	}

	private static boolean isDateTime(Class<?> keyClass) {
		return keyClass == LocalDate.class || keyClass == LocalDateTime.class || keyClass == OffsetDateTime.class;
	}

	private static Column keyColumn(Table parent, List<PartitionPlanIssue> issues) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null || partitioning.getPartitioningType() == null
				|| !"RANGE".equals(partitioning.getPartitioningType().getSqlValue())) {
			issues.add(error(Code.NOT_RANGE_PARTITIONED, null, null, "Not partitioned by RANGE: " + parent.getName()));
			return null;
		}
		if (partitioning.getPartitioningColumns().size() != 1) {
			issues.add(error(Code.UNSUPPORTED_KEY, null, null, "The partition key must be one column: "
					+ partitioning.getPartitioningColumns().size() + " key elements in " + parent.getName()));
			return null;
		}
		String name = partitioning.getPartitioningColumns().get(0).getName();
		Column column = parent.getColumns().get(name);
		if (column == null) {
			issues.add(error(Code.UNSUPPORTED_KEY, null, null,
					"The partition key is not a column of " + parent.getName() + ": " + name));
		}
		return column;
	}

	private static PartitionPlanIssue error(Code code, String partitionName, LocalDateTime periodStart,
			String message) {
		return new PartitionPlanIssue(Severity.ERROR, code, partitionName, periodStart, message);
	}

	static String sha256(String text) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
