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
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.ReferenceColumnCollection;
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
		return plan(policy, parent, partitions, otherTableNames, ddlFactory, identifierLimit, now, null);
	}

	/**
	 * Plans with a reader of the default partition: rows of a new partition in the
	 * default partition are found when planned, and moved when the policy asks
	 * for it. See {@code docs/development/partition-default-rows.md}.
	 *
	 * @param defaultRows reads the default partition, or {@code null} to only warn
	 *                    that it exists
	 * @see #plan(PartitionPolicy, Table, List, Collection, PartitionDdlFactory,
	 *      IdentifierLimit, Instant)
	 */
	public PartitionPlan plan(PartitionPolicy policy, Table parent, List<ExistingPartition> partitions,
			Collection<String> otherTableNames, PartitionDdlFactory ddlFactory, IdentifierLimit identifierLimit,
			Instant now, DefaultPartitionRows.Reader defaultRows) {
		return plan(policy, parent, partitions, otherTableNames, ddlFactory, identifierLimit, now, defaultRows, null);
	}

	/**
	 * Plans with a resolver of expression keys: a RANGE key of one recognized
	 * expression, such as {@code date_trunc('month', created)}, is planned. See
	 * {@code docs/development/partition-expression-keys.md}.
	 *
	 * @param keys resolves an expression key, or {@code null}: an expression key
	 *             is then not supported
	 * @see #plan(PartitionPolicy, Table, List, Collection, PartitionDdlFactory,
	 *      IdentifierLimit, Instant, DefaultPartitionRows.Reader)
	 */
	public PartitionPlan plan(PartitionPolicy policy, Table parent, List<ExistingPartition> partitions,
			Collection<String> otherTableNames, PartitionDdlFactory ddlFactory, IdentifierLimit identifierLimit,
			Instant now, DefaultPartitionRows.Reader defaultRows, PartitionKey.Resolver keys) {
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(parent, "parent");
		Objects.requireNonNull(now, "now");
		List<ExistingPartition> sorted = new ArrayList<>(partitions == null ? List.of() : partitions);
		sorted.sort(Comparator.comparing((ExistingPartition p) -> String.valueOf(p.schemaName()))
				.thenComparing(ExistingPartition::name));
		LocalDateTime current = policy.interval().floor(LocalDateTime.ofInstant(now, policy.timeZone()));
		List<PartitionPlanIssue> issues = new ArrayList<>();
		PartitionKey key = key(policy, parent, keys, issues);
		if (key == null) {
			return new PartitionPlan(policy, now, current, null, true, List.of(), null, List.of(), List.of(), 0, issues,
					List.of());
		}
		Class<?> keyClass = key.valueClass();
		if (!checkInterval(policy, key, now, ddlFactory, issues)) {
			return new PartitionPlan(policy, now, current, key, true, List.of(), null, List.of(), List.of(), 0, issues,
					List.of());
		}
		List<ExistingPartition> ranges = new ArrayList<>();
		boolean hasDefault = false;
		ExistingPartition defaultPartition = null;
		boolean stopped = false;
		for (ExistingPartition partition : sorted) {
			PartitionBound bound = partition.bound();
			switch (bound.type()) {
			case DEFAULT -> {
				hasDefault = true;
				defaultPartition = partition;
			}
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
		boolean upperOnly = ddlFactory != null && ddlFactory.upperBoundsOnly();
		if (upperOnly && !stopped) {
			// the partition up to MAXVALUE takes the place of the default partition
			for (int i = ranges.size() - 1; i >= 0; i--) {
				ExistingPartition range = ranges.get(i);
				if (range.bound().upper().get(0).kind() == PartitionBoundValue.Kind.MAXVALUE && defaultPartition == null) {
					defaultPartition = range;
					hasDefault = true;
					ranges.remove(i);
				}
			}
		}
		if (!stopped && key.isExpression()) {
			stopped = !aligned(key, ranges, keys, issues);
		}
		LocalDateTime cutoff = policy.retention() == null ? null : policy.interval().plus(current, -policy.retention());
		// bounds of an expression key of type timestamptz, computed by the database
		List<PartitionBoundValue> computed = key.databaseBounds() ? computeBounds(policy, key, current, cutoff, keys)
				: null;
		if (computed != null && !increasing(computed, policy.ahead() + 2)) {
			issues.add(error(Code.KEY_BOUNDS_INVALID, null, current,
					"The bounds computed by the database for " + key.describe() + " repeat or go backwards: "
							+ computed));
			stopped = true;
		}
		if (stopped) {
			return new PartitionPlan(policy, now, current, key, true, List.of(), null, List.of(), List.of(), 0, issues,
					List.of());
		}
		int behind = 0;
		if (upperOnly && computed == null) {
			behind = periodsBehind(policy, keyClass, current, ranges, issues);
			if (behind < 0) {
				return new PartitionPlan(policy, now, current, key, true, List.of(), null, List.of(), List.of(), 0,
						issues, List.of());
			}
		}
		// periods and their bounds; with upper bounds only, from the highest bound
		List<PlannedPeriod> periods = new ArrayList<>();
		for (int i = -behind; i <= policy.ahead(); i++) {
			LocalDateTime start = policy.interval().plus(current, i);
			LocalDateTime end = policy.interval().plus(current, i + 1);
			PartitionBoundValue lower = computed != null ? computed.get(i) : value(start, keyClass, policy);
			PartitionBoundValue upper = computed != null ? computed.get(i + 1) : value(end, keyClass, policy);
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
			return new PartitionPlan(policy, now, current, key, true, List.of(), null, List.of(), List.of(), 0, issues,
					List.of());
		}
		List<PlannedPartition> creates = creates(policy, parent, periods, ranges, hasDefault,
				upperOnly && defaultPartition != null ? defaultPartition.name() : null, sorted, otherTableNames,
				ddlFactory, identifierLimit, issues);
		if (defaultPartition != null && defaultRows != null && !creates.isEmpty()) {
			creates = moves(policy, parent, key, defaultPartition, creates, ddlFactory, defaultRows, issues);
		}
		if (upperOnly) {
			creates = contiguous(periods, ranges, creates, issues);
		}
		PartitionBoundValue retentionBoundary = null;
		List<PlannedPartition> expired = List.of();
		if (cutoff != null) {
			retentionBoundary = computed != null ? computed.getLast() : value(cutoff, keyClass, policy);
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
		return new PartitionPlan(policy, now, current, key, false, creates, retentionBoundary, expired, detaches,
				deferred, issues, finalizes);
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
						"A detach of " + partition.name()
								+ " is pending; no partition is detached until it is finished (expiry.finalizePending)"));
			}
			return List.of();
		}
		boolean supported = ddlFactory != null && ddlFactory.finishesPendingDetaches();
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
							"A start record of a detach by sqlapp outside a transaction matches the database, the table, the partition and its bound; checked when applied."))));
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
		boolean upperOnly = ddlFactory != null && ddlFactory.upperBoundsOnly();
		boolean detachLowest = ddlFactory != null && ddlFactory.detachesLowestUnbounded();
		List<PlannedPartition> candidates = new ArrayList<>();
		for (PlannedPartition partition : expired) {
			if (pending.contains(PartitionMaintenance.qualified(partition.schemaName(), partition.name()))) {
				continue;
			}
			// with upper bounds only (MySQL), the lowest partition always holds every older value
			if (partition.bound().lower().get(0).kind() == PartitionBoundValue.Kind.MINVALUE && !detachLowest) {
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
		String precondition = upperOnly
				? "The rows are exchanged into an empty table of the same structure, and the partition is dropped only when it is empty; checked when applied."
				: "Foreign keys that reference the table allow the detach; the detach takes a SHARE lock on the referencing tables.";
		for (PlannedPartition candidate : candidates.subList(0, limit)) {
			List<SqlOperation> sql = List.of();
			if (supported) {
				Table partition = new Table(candidate.name());
				partition.setSchemaName(candidate.schemaName());
				sql = ddlFactory.detachPartition(parent, partition, mode);
			}
			result.add(new PlannedPartition(candidate.schemaName(), candidate.name(), candidate.bound(), null, sql,
					ddlFactory == null || !ddlFactory.requiresNoTransaction(mode),
					List.of(PartitionPrecondition.enforcedByDdl(precondition))));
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

	/** Precondition of a new partition while a default partition exists. */
	private static final String NO_DEFAULT_ROWS = "The default partition has no rows in the range of the new partition.";

	/** Precondition of a new partition split out of the partition up to MAXVALUE. */
	private static final String NO_UNBOUNDED_ROWS = "The partition up to MAXVALUE has no rows, so the split copies none.";

	/**
	 * Counts the periods between the highest bound and the current period, for a
	 * database with upper bounds only: a partition added above the highest bound
	 * takes everything down to it, so the missing periods are created too.
	 *
	 * @return the number of periods to create before the current one, or -1 with
	 *         an error when the highest bound is not at the start of a period or
	 *         more periods are missing than the policy keeps
	 */
	private static int periodsBehind(PartitionPolicy policy, Class<?> keyClass, LocalDateTime current,
			List<ExistingPartition> ranges, List<PartitionPlanIssue> issues) {
		PartitionBoundValue highest = null;
		ExistingPartition owner = null;
		for (ExistingPartition range : ranges) {
			PartitionBoundValue upper = range.bound().upper().get(0);
			if (upper.kind() == PartitionBoundValue.Kind.VALUE && (highest == null || upper.compareTo(highest) > 0)) {
				highest = upper;
				owner = range;
			}
		}
		if (highest == null) {
			return 0;
		}
		int limit = Math.max(policy.ahead() + 1, policy.retention() == null ? 0 : policy.retention());
		LocalDateTime start = current;
		for (int behind = 0;; behind++) {
			PartitionBoundValue value = value(start, keyClass, policy);
			if (value == null) {
				issues.add(error(Code.LOCAL_TIME_NOT_UNIQUE, null, start, "The period boundary " + start
						+ " does not exist or exists twice in " + policy.timeZone()));
				return -1;
			}
			int order = value.compareTo(highest);
			if (order == 0) {
				return behind;
			}
			if (order < 0) {
				if (behind == 0) {
					// the highest bound is above the current period
					return 0;
				}
				issues.add(error(Code.BOUND_NOT_ALIGNED, owner.name(), null, "The highest bound of the partition "
						+ owner.name() + " is not at the start of a " + policy.interval()
						+ ", so a new partition cannot start there: " + owner.bound().expression()));
				return -1;
			}
			if (behind >= limit) {
				issues.add(error(Code.PERIODS_MISSING, owner.name(), current, "The highest partition "
						+ owner.name() + " ends more than " + limit + " periods before the current one ("
						+ owner.bound().expression() + "); a new partition would take all of them. "
						+ "Add partitions up to the current period by hand"));
				return -1;
			}
			start = policy.interval().plus(start, -1);
		}
	}

	/**
	 * Counts the rows of each new partition in the default partition, in one read,
	 * and plans the move of them when the policy asks for it.
	 *
	 * @return the partitions to create; a partition whose rows are not moved is
	 *         left out with an error
	 */
	private static List<PlannedPartition> moves(PartitionPolicy policy, Table parent, PartitionKey keyColumn,
			ExistingPartition defaultPartition, List<PlannedPartition> creates, PartitionDdlFactory ddlFactory,
			DefaultPartitionRows.Reader reader, List<PartitionPlanIssue> issues) {
		boolean move = policy.movesDefaultRows();
		long maxRows = move ? policy.defaultPartition().maxRows() : 0;
		long limit = move ? maxRows + 1 : 1;
		List<Long> counts = reader.count(parent, defaultPartition, keyColumn,
				creates.stream().map(PlannedPartition::bound).toList(), limit);
		if (ddlFactory != null && ddlFactory.upperBoundsOnly()) {
			return splits(policy, defaultPartition, creates, counts, issues);
		}
		List<PlannedPartition> result = new ArrayList<>();
		List<Integer> moving = new ArrayList<>();
		for (int i = 0; i < creates.size(); i++) {
			PlannedPartition create = creates.get(i);
			long rows = counts.get(i);
			if (rows == 0) {
				result.add(create);
			} else if (!move) {
				issues.add(error(Code.DEFAULT_PARTITION_HAS_ROWS, create.name(), create.periodStart(),
						"The default partition " + defaultPartition.name() + " has rows of the range of the new partition "
								+ create.name() + "; set defaultPartition.moveRows in the policy to move them"));
			} else if (rows > maxRows) {
				issues.add(error(Code.DEFAULT_ROWS_OVER_LIMIT, create.name(), create.periodStart(),
						"The default partition " + defaultPartition.name() + " has more than " + maxRows
								+ " rows of the range of the new partition " + create.name()
								+ " (defaultPartition.maxRows)"));
			} else {
				moving.add(result.size());
				result.add(create);
			}
		}
		if (moving.isEmpty()) {
			return result;
		}
		if (ddlFactory == null
				|| !ddlFactory.supportedOperations().contains(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS)) {
			issues.add(error(Code.UNSUPPORTED_OPERATION, null, null,
					"The database cannot move rows out of the default partition"));
			return removeAt(result, moving);
		}
		DefaultPartitionRows.Facts facts = reader.facts(parent, defaultPartition);
		List<String> problems = facts.problems();
		if (!problems.isEmpty()) {
			for (String problem : problems) {
				issues.add(error(Code.DEFAULT_ROWS_NOT_MOVABLE, defaultPartition.name(), null,
						problem + "; rows are not moved out of the default partition " + defaultPartition.name()));
			}
			return removeAt(result, moving);
		}
		if (!facts.publications().isEmpty()) {
			issues.add(new PartitionPlanIssue(Severity.WARNING, Code.DEFAULT_PARTITION_PUBLISHED,
					defaultPartition.name(), null,
					"The table is published (" + String.join(", ", facts.publications())
							+ "): logical replication sees the move of rows out of the default partition as a delete and an insert"));
		}
		Table defaultTable = new Table(defaultPartition.name());
		defaultTable.setSchemaName(defaultPartition.schemaName());
		for (int index : moving) {
			PlannedPartition create = result.get(index);
			Table partition = new Table(create.name());
			partition.setSchemaName(create.schemaName());
			DefaultRowMove.Sql sql;
			try {
				sql = ddlFactory.moveDefaultRows(parent, partition, create.bound(), defaultTable, keyColumn,
						facts.columns());
			} catch (IllegalArgumentException e) {
				issues.add(error(Code.UNSUPPORTED_OPERATION, create.name(), create.periodStart(), e.getMessage()));
				result.set(index, null);
				continue;
			}
			long rows = counts.get(creates.indexOf(create));
			List<PartitionPrecondition> preconditions = new ArrayList<>();
			for (PartitionPrecondition precondition : create.preconditions()) {
				if (!NO_DEFAULT_ROWS.equals(precondition.description())) {
					preconditions.add(precondition);
				}
			}
			preconditions.add(PartitionPrecondition.confirmed(
					"No foreign key references the table, the table and the default partition have no row triggers or rules, "
							+ "and the default partition is an ordinary table; checked again under the lock."));
			preconditions.add(PartitionPrecondition.enforcedByDdl(
					"The rows of the range in the default partition are moved, at most " + maxRows
							+ "; they are counted again under the lock and the attach checks that none is left."));
			DefaultRowMove defaultRowMove = new DefaultRowMove(defaultPartition.schemaName(), defaultPartition.name(),
					facts.id(), rows, maxRows, facts.columns(), sql);
			result.set(index, new PlannedPartition(create.schemaName(), create.name(), create.bound(),
					create.periodStart(), sql.list(), true, preconditions, defaultRowMove));
		}
		return result.stream().filter(Objects::nonNull).toList();
	}

	/**
	 * Plans the splits of the partition up to MAXVALUE on a database with upper
	 * bounds only: each split copies every row of that partition, so the count is
	 * of all its rows.
	 */
	private static List<PlannedPartition> splits(PartitionPolicy policy, ExistingPartition unbounded,
			List<PlannedPartition> creates, List<Long> counts, List<PartitionPlanIssue> issues) {
		boolean move = policy.movesDefaultRows();
		long maxRows = move ? policy.defaultPartition().maxRows() : 0;
		List<PlannedPartition> result = new ArrayList<>();
		for (int i = 0; i < creates.size(); i++) {
			PlannedPartition create = creates.get(i);
			long rows = counts.get(i);
			List<PartitionPrecondition> preconditions = new ArrayList<>();
			for (PartitionPrecondition precondition : create.preconditions()) {
				if (!NO_UNBOUNDED_ROWS.equals(precondition.description())) {
					preconditions.add(precondition);
				}
			}
			if (rows == 0) {
				preconditions.add(PartitionPrecondition.confirmed(NO_UNBOUNDED_ROWS));
				result.add(new PlannedPartition(create.schemaName(), create.name(), create.bound(),
						create.periodStart(), create.sql(), create.transactional(), preconditions));
			} else if (!move) {
				issues.add(error(Code.DEFAULT_PARTITION_HAS_ROWS, create.name(), create.periodStart(),
						"The partition " + unbounded.name() + " up to MAXVALUE has rows, which the split for "
								+ create.name() + " copies while it blocks writes; set defaultPartition.moveRows in the policy to split it"));
			} else if (rows > maxRows) {
				issues.add(error(Code.DEFAULT_ROWS_OVER_LIMIT, create.name(), create.periodStart(),
						"The partition " + unbounded.name() + " up to MAXVALUE has more than " + maxRows
								+ " rows, all of which the split for " + create.name() + " copies (defaultPartition.maxRows)"));
			} else {
				preconditions.add(PartitionPrecondition.confirmed("The partition " + unbounded.name()
						+ " up to MAXVALUE has " + rows + " rows, at most " + maxRows
						+ "; the split copies all of them and blocks writes while it runs."));
				result.add(new PlannedPartition(create.schemaName(), create.name(), create.bound(),
						create.periodStart(), create.sql(), create.transactional(), preconditions,
						new DefaultRowMove(unbounded.schemaName(), unbounded.name(), 0, rows, maxRows, List.of(),
								null)));
			}
		}
		return result;
	}

	/**
	 * With upper bounds only, a partition takes everything down to the bound
	 * before it, so a partition is created only when every period below it is held
	 * or created too.
	 */
	private static List<PlannedPartition> contiguous(List<PlannedPeriod> periods, List<ExistingPartition> ranges,
			List<PlannedPartition> creates, List<PartitionPlanIssue> issues) {
		List<PlannedPartition> result = new ArrayList<>();
		String gap = null;
		for (PlannedPeriod period : periods) {
			if (ranges.stream().anyMatch(e -> holds(e.bound(), period.bound))) {
				continue;
			}
			PlannedPartition create = creates.stream().filter(c -> c.name().equals(period.name)).findFirst()
					.orElse(null);
			if (create == null) {
				if (gap == null) {
					gap = period.name;
				}
				continue;
			}
			if (gap == null) {
				result.add(create);
			} else {
				issues.add(error(Code.PERIODS_MISSING, create.name(), create.periodStart(), "The partition "
						+ create.name() + " is not created because " + gap
						+ " before it is not: it would take that period too"));
			}
		}
		return result;
	}

	private static List<PlannedPartition> removeAt(List<PlannedPartition> list, List<Integer> indexes) {
		List<PlannedPartition> result = new ArrayList<>();
		for (int i = 0; i < list.size(); i++) {
			if (!indexes.contains(i)) {
				result.add(list.get(i));
			}
		}
		return result;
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
			List<ExistingPartition> ranges, boolean hasDefault, String unbounded, List<ExistingPartition> all,
			Collection<String> otherTableNames, PartitionDdlFactory ddlFactory, IdentifierLimit identifierLimit,
			List<PartitionPlanIssue> issues) {
		Set<String> usedNames = new HashSet<>();
		all.forEach(p -> usedNames.add(p.name()));
		if (otherTableNames != null) {
			usedNames.addAll(otherTableNames);
		}
		String schemaName = policy.schemaName() != null ? policy.schemaName() : parent.getSchemaName();
		List<PartitionPrecondition> preconditions = new ArrayList<>();
		if (unbounded != null) {
			issues.add(new PartitionPlanIssue(Severity.WARNING, Code.DEFAULT_PARTITION_PRESENT, unbounded, null,
					"A partition up to MAXVALUE exists: a new partition is made by splitting it, which copies all of its rows "
							+ "and blocks writes while it runs. Keep it empty by creating partitions ahead."));
			preconditions.add(PartitionPrecondition.unconfirmed(NO_UNBOUNDED_ROWS));
		} else if (hasDefault) {
			issues.add(new PartitionPlanIssue(Severity.WARNING, Code.DEFAULT_PARTITION_PRESENT, null, null,
					"A default partition exists: adding a partition scans the default partition while it holds the lock on the parent, "
							+ "and fails when the default partition has rows of the new range. A large default partition keeps the lock long."));
			preconditions.add(PartitionPrecondition.enforcedByDdl(NO_DEFAULT_ROWS));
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
					boolean unboundedHolder = holder.bound().upper().get(0).kind() == PartitionBoundValue.Kind.MAXVALUE;
					issues.add(new PartitionPlanIssue(Severity.WARNING,
							unboundedHolder ? Code.COVERED_BY_UNBOUNDED_PARTITION : Code.COVERED_BY_LARGER_PARTITION,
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
					sql = unbounded != null
							? ddlFactory.splitUnboundedPartition(parent, partition, period.bound, unbounded,
									policy.fileGroup())
							: ddlFactory.createPartition(parent, partition, period.bound);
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

	/**
	 * Checks what the interval needs of the key and the policy: an hour needs a
	 * date-time key and, for an instant key, a time zone without future offset
	 * changes; the names of the periods to keep must differ; the number of periods
	 * to keep is checked against {@code maxPartitions} and the dialect.
	 *
	 * @return false when the table is stopped
	 */
	private static boolean checkInterval(PartitionPolicy policy, PartitionKey key, Instant now,
			PartitionDdlFactory ddlFactory, List<PartitionPlanIssue> issues) {
		if (policy.interval().unit() == PartitionInterval.Unit.HOUR) {
			if (key.valueClass() == LocalDate.class) {
				issues.add(error(Code.UNSUPPORTED_KEY, null, null,
						"An HOUR policy needs a date-time key, not a date: " + key.describe()));
				return false;
			}
			if (key.valueClass() == OffsetDateTime.class
					&& policy.timeZone().getRules().nextTransition(now) != null) {
				issues.add(error(Code.TIME_ZONE_NOT_FIXED, null, null, "The time zone " + policy.timeZone().getId()
						+ " changes its offset after " + now + " (such as daylight saving time), which would fall"
						+ " on an hour boundary of the key " + key.describe()
						+ "; use UTC or a time zone without offset changes for an HOUR policy"));
				return false;
			}
		}
		long kept = policy.keptPeriods();
		if (policy.maxPartitions() != null && kept > policy.maxPartitions()) {
			issues.add(error(Code.MANY_PARTITIONS, null, null, "The policy keeps " + kept
					+ " periods (ahead + 1 plus the retention), more than maxPartitions " + policy.maxPartitions()));
			return false;
		}
		Integer warning = ddlFactory == null ? null : ddlFactory.manyPartitionsWarning();
		if (policy.maxPartitions() == null && warning != null && kept > warning) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.WARNING, Code.MANY_PARTITIONS, null, null,
					"The policy keeps " + kept + " periods (ahead + 1 plus the retention); with more than " + warning
							+ " partitions of one table the database may plan queries slowly"));
		}
		LocalDateTime start = policy.interval().floor(LocalDateTime.ofInstant(now, policy.timeZone()));
		long from = policy.retention() == null ? 0 : -policy.retention();
		Map<String, LocalDateTime> names = new HashMap<>();
		for (long i = from; i <= policy.ahead(); i++) {
			LocalDateTime period = policy.interval().plus(start, i);
			LocalDateTime other = names.put(policy.partitionName(period), period);
			if (other != null) {
				issues.add(error(Code.NAME_IN_USE, policy.partitionName(period), period,
						"The name template " + policy.nameTemplate() + " gives the same name to the periods from "
								+ other + " and from " + period + "; it must tell the periods of " + policy.interval()
								+ " apart"));
				return false;
			}
		}
		return true;
	}

	private static boolean isDateTime(Class<?> keyClass) {
		return keyClass == LocalDate.class || keyClass == LocalDateTime.class || keyClass == OffsetDateTime.class;
	}

	/**
	 * Resolves the key: one date or date-time column, or one expression that the
	 * resolver recognizes, whose unit and time zone are those of the policy.
	 *
	 * @return the key, or {@code null} with an error
	 */
	private static PartitionKey key(PartitionPolicy policy, Table parent, PartitionKey.Resolver keys,
			List<PartitionPlanIssue> issues) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null || (partitioning.getPartitioningType() != PartitioningType.Range
				&& partitioning.getPartitioningType() != PartitioningType.RangeColumns
				&& partitioning.getPartitionSchemeName() == null)) {
			issues.add(error(Code.NOT_RANGE_PARTITIONED, null, null, "Not partitioned by RANGE: " + parent.getName()));
			return null;
		}
		ReferenceColumnCollection elements = partitioning.getPartitioningColumns();
		if (elements.size() != 1) {
			issues.add(error(Code.UNSUPPORTED_KEY, null, null,
					"The partition key must be one column or one expression: " + elements.size()
							+ " key elements in " + parent.getName()));
			return null;
		}
		ReferenceColumn element = elements.get(0);
		if (element.isExpression()) {
			return expressionKey(policy, parent, element.getExpression(), keys, issues);
		}
		String name = element.getName();
		Column column = parent.getColumns().get(name);
		if (column == null) {
			issues.add(error(Code.UNSUPPORTED_KEY, null, null,
					"The partition key is not a column of " + parent.getName() + ": " + name));
			return null;
		}
		Class<?> keyClass = PartitionKeyTypes.valueClassOf(column.getDataType());
		if (!isDateTime(keyClass)) {
			issues.add(error(Code.UNSUPPORTED_KEY, null, null, "The partition key must be a date or date-time column: "
					+ column.getName() + " " + column.getDataType()));
			return null;
		}
		return PartitionKey.column(name, keyClass);
	}

	private static PartitionKey expressionKey(PartitionPolicy policy, Table parent, String expression,
			PartitionKey.Resolver keys, List<PartitionPlanIssue> issues) {
		if (keys == null) {
			issues.add(error(Code.UNSUPPORTED_KEY, null, null, "The partition key of " + parent.getName()
					+ " is an expression, which partition maintenance supports only when the database resolves it: "
					+ expression));
			return null;
		}
		PartitionKey key;
		try {
			key = keys.resolve(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			issues.add(error(Code.UNSUPPORTED_KEY, null, null, "The partition key of " + parent.getName()
					+ " is an expression that partition maintenance does not support (" + e.getMessage() + "): "
					+ expression));
			return null;
		}
		if (!key.accepts(policy.interval())) {
			issues.add(error(Code.KEY_UNIT_MISMATCH, null, null,
					"The partition key " + key.describe() + " of " + parent.getName() + " is by " + key.unit()
							+ (key.kind() == PartitionKey.Kind.CONVERTED ? " or longer periods" : "")
							+ ", but the interval of the policy is " + policy.interval()));
			return null;
		}
		if (key.timeZone() != null && !key.timeZone().getId().equals(policy.timeZone().getId())) {
			issues.add(error(Code.KEY_TIME_ZONE_MISMATCH, null, null,
					"The partition key " + key.describe() + " of " + parent.getName() + " uses the time zone "
							+ key.timeZone().getId() + ", but the time zone of the policy is "
							+ policy.timeZone().getId()));
			return null;
		}
		return key;
	}

	/**
	 * Checks that every finite bound of an existing partition is at the start of
	 * a unit of an expression key.
	 *
	 * @return false with an error for each partition that is not
	 */
	private static boolean aligned(PartitionKey key, List<ExistingPartition> ranges, PartitionKey.Resolver keys,
			List<PartitionPlanIssue> issues) {
		List<ExistingPartition> owners = new ArrayList<>();
		List<Object> values = new ArrayList<>();
		for (ExistingPartition range : ranges) {
			for (PartitionBoundValue value : List.of(range.bound().lower().get(0), range.bound().upper().get(0))) {
				if (value.kind() == PartitionBoundValue.Kind.VALUE) {
					owners.add(range);
					values.add(value.value());
				}
			}
		}
		List<Object> starts = new ArrayList<>();
		if (key.databaseBounds()) {
			List<Instant> instants = values.stream().map(v -> ((OffsetDateTime) v).toInstant()).toList();
			starts.addAll(keys.truncate(key, instants));
			values = new ArrayList<>(instants);
		} else {
			for (Object value : values) {
				starts.add(key.unit().floor((LocalDateTime) value));
			}
		}
		Set<String> reported = new LinkedHashSet<>();
		for (int i = 0; i < values.size(); i++) {
			if (!values.get(i).equals(starts.get(i)) && reported.add(owners.get(i).name())) {
				issues.add(error(Code.BOUND_NOT_ALIGNED, owners.get(i).name(), null,
						"A bound of the partition " + owners.get(i).name() + " is not at the start of a "
								+ key.unit() + " of the key " + key.describe() + ", so it cannot be matched to the periods of the policy: "
								+ owners.get(i).bound().expression()));
			}
		}
		return reported.isEmpty();
	}

	/**
	 * Computes with the database the start of each period from the current one to
	 * the end of the last ahead, then the retention boundary when there is one,
	 * from an instant inside each period, as UTC instants.
	 */
	private static List<PartitionBoundValue> computeBounds(PartitionPolicy policy, PartitionKey key,
			LocalDateTime current, LocalDateTime cutoff, PartitionKey.Resolver keys) {
		List<LocalDateTime> starts = new ArrayList<>();
		for (int i = 0; i <= policy.ahead() + 1; i++) {
			starts.add(policy.interval().plus(current, i));
		}
		if (cutoff != null) {
			starts.add(cutoff);
		}
		List<Instant> inside = starts.stream().map(start -> (switch (key.unit().unit()) {
		case HOUR -> start.plusMinutes(30);
		case DAY -> start.plusHours(12);
		case MONTH -> start.plusDays(14);
		case YEAR -> start.plusMonths(6);
		}).atZone(key.timeZone()).toInstant()).toList();
		List<PartitionBoundValue> result = new ArrayList<>();
		for (Instant instant : keys.truncate(key, inside)) {
			OffsetDateTime value = OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
			result.add(PartitionBoundValue.of(value.toString(), value));
		}
		return result;
	}

	/**
	 * @return true when the first {@code count} values increase strictly and a
	 *         retention boundary after them is before the first
	 */
	private static boolean increasing(List<PartitionBoundValue> values, int count) {
		for (int i = 1; i < count; i++) {
			if (values.get(i - 1).compareTo(values.get(i)) >= 0) {
				return false;
			}
		}
		return values.size() == count || values.getLast().compareTo(values.getFirst()) < 0;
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
