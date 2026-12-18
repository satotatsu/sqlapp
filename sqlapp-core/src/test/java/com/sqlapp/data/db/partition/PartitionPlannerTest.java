package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Table;

class PartitionPlannerTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	/** 2026-12-05 10:00 in Tokyo. */
	private static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");
	private static final IdentifierLimit PG = IdentifierLimit.bytes(63, StandardCharsets.UTF_8);

	private final PartitionPlanner planner = new PartitionPlanner();

	private static Table parent(DataType keyType) {
		Table table = new Table("events");
		table.setSchemaName("public");
		table.getColumns().add(new Column("created").setDataType(keyType));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType("RANGE");
		table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created"));
		return table;
	}

	private static PartitionPolicy monthly(Integer ahead, Integer retentionMonths) {
		return new PartitionPolicy("events-monthly", null, "events", PartitionInterval.MONTH, TOKYO, ahead,
				retentionMonths, null);
	}

	private static ExistingPartition range(String name, String lower, String upper) {
		return new ExistingPartition("public", name, PartitionBound.range(List.of(PartitionBoundValue.of(lower)),
				List.of(PartitionBoundValue.of(upper)), "FOR VALUES FROM ('" + lower + "') TO ('" + upper + "')"));
	}

	private PartitionPlan plan(PartitionPolicy policy, Table parent, List<ExistingPartition> partitions) {
		return planner.plan(policy, parent, partitions, List.of(), null, PG, NOW);
	}

	private static List<String> names(List<PlannedPartition> partitions) {
		return partitions.stream().map(PlannedPartition::name).toList();
	}

	private static long count(PartitionPlan plan, Code code) {
		return plan.issues().stream().filter(i -> i.code() == code).count();
	}

	@Test
	void plansTheCurrentPeriodAndTheAheadPeriods() {
		// the example of the specification: 2026-12-05, MONTH, ahead 3
		PartitionPlan plan = plan(monthly(3, null), parent(DataType.DATE), List.of());
		assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), plan.currentPeriodStart());
		assertEquals(List.of("events_p202612", "events_p202701", "events_p202702", "events_p202703"),
				names(plan.creates()));
		PartitionBound january = plan.creates().get(1).bound();
		assertEquals(LocalDate.of(2027, 1, 1), january.lower().get(0).value());
		assertEquals(LocalDate.of(2027, 2, 1), january.upper().get(0).value());
		assertFalse(plan.stopped());
		// no dialect: listed, with an error that they cannot be applied
		assertEquals(1, count(plan, Code.UNSUPPORTED_OPERATION));
	}

	@Test
	void aheadIsOneByDefault() {
		assertEquals(2, plan(monthly(null, null), parent(DataType.DATE), List.of()).creates().size());
	}

	@Test
	void treatsAPartitionWithTheSameBoundAsCreatedWhateverItsName() {
		PartitionPlan plan = plan(monthly(1, null), parent(DataType.DATE),
				List.of(range("december", "2026-12-01", "2027-01-01")));
		assertEquals(List.of("events_p202701"), names(plan.creates()));
		assertEquals(0, count(plan, Code.COVERED_BY_LARGER_PARTITION));
	}

	@Test
	void usesThePolicyTimeZoneForTheCurrentPeriod() {
		// 2026-11-30T16:00Z is already December in Tokyo
		PartitionPlan plan = planner.plan(monthly(0, null), parent(DataType.DATE), List.of(), List.of(), null, PG,
				Instant.parse("2026-11-30T16:00:00Z"));
		assertEquals(List.of("events_p202612"), names(plan.creates()));
	}

	@Test
	void writesTimestampWithTimeZoneBoundsWithTheOffsetOfThePolicyZone() {
		PartitionPlan plan = plan(monthly(0, null), parent(DataType.TIMESTAMP_WITH_TIMEZONE), List.of());
		assertEquals(OffsetDateTime.of(2026, 12, 1, 0, 0, 0, 0, ZoneOffset.ofHours(9)),
				plan.creates().get(0).bound().lower().get(0).value());
	}

	@Test
	void comparesExistingTimestampWithTimeZoneBoundsOnTheTimeLine() {
		// read in a UTC session: 2026-12-01 00:00+09 is 2026-11-30 15:00+00
		PartitionPlan plan = plan(monthly(0, null), parent(DataType.TIMESTAMP_WITH_TIMEZONE),
				List.of(range("events_p202612", "2026-11-30 15:00:00+00", "2026-12-31 15:00:00+00")));
		assertTrue(plan.creates().isEmpty());
		assertFalse(plan.hasErrors());
	}

	@Test
	void usesLocalWallTimeForTimestampWithoutTimeZone() {
		PartitionPlan plan = plan(
				new PartitionPolicy("daily", null, "events", PartitionInterval.DAY, TOKYO, 0, null, null),
				parent(DataType.TIMESTAMP), List.of());
		assertEquals(LocalDateTime.of(2026, 12, 5, 0, 0), plan.creates().get(0).bound().lower().get(0).value());
		assertEquals("events_p20261205", plan.creates().get(0).name());
	}

	@Test
	void doesNotAddUpTwentyFourHoursForDays() {
		// New York leaves daylight saving time on 2026-11-01: that day has 25 hours
		ZoneId newYork = ZoneId.of("America/New_York");
		PartitionPlan plan = planner.plan(
				new PartitionPolicy("daily", null, "events", PartitionInterval.DAY, newYork, 1, null, null),
				parent(DataType.TIMESTAMP_WITH_TIMEZONE), List.of(), List.of(), null, PG,
				Instant.parse("2026-11-01T12:00:00Z"));
		PartitionBound first = plan.creates().get(0).bound();
		assertEquals(OffsetDateTime.of(2026, 11, 1, 0, 0, 0, 0, ZoneOffset.ofHours(-4)), first.lower().get(0).value());
		assertEquals(OffsetDateTime.of(2026, 11, 2, 0, 0, 0, 0, ZoneOffset.ofHours(-5)), first.upper().get(0).value());
	}

	@Test
	void rejectsABoundaryThatDoesNotExistInLocalTime() {
		// Santiago enters daylight saving time at midnight: 2026-09-06T00:00 does not
		// exist
		ZoneId santiago = ZoneId.of("America/Santiago");
		assertTrue(santiago.getRules().getValidOffsets(LocalDateTime.of(2026, 9, 6, 0, 0)).isEmpty());
		PartitionPlan plan = planner.plan(
				new PartitionPolicy("daily", null, "events", PartitionInterval.DAY, santiago, 2, null, null),
				parent(DataType.TIMESTAMP_WITH_TIMEZONE), List.of(), List.of(), null, PG,
				Instant.parse("2026-09-04T12:00:00Z"));
		// 09-04 is planned; 09-05 ends and 09-06 starts at the missing midnight
		assertEquals(List.of("events_p20260904"), names(plan.creates()));
		assertEquals(2, count(plan, Code.LOCAL_TIME_NOT_UNIQUE));
		assertTrue(plan.issues().stream().anyMatch(i -> i.message().contains("America/Santiago")));
		// a key without a time zone keeps the local wall time
		PartitionPlan local = planner.plan(
				new PartitionPolicy("daily", null, "events", PartitionInterval.DAY, santiago, 2, null, null),
				parent(DataType.TIMESTAMP), List.of(), List.of(), null, PG, Instant.parse("2026-09-04T12:00:00Z"));
		assertEquals(3, local.creates().size());
	}

	@Test
	void reportsALargerPartitionOnce() {
		PartitionPlan plan = plan(monthly(2, null), parent(DataType.DATE),
				List.of(range("events_2026q4", "2026-10-01", "2027-01-01")));
		assertEquals(List.of("events_p202701", "events_p202702"), names(plan.creates()));
		assertEquals(1, count(plan, Code.COVERED_BY_LARGER_PARTITION));
		assertFalse(plan.stopped());
	}

	@Test
	void reportsAnUnboundedPartition() {
		ExistingPartition rest = new ExistingPartition("public", "events_rest",
				PartitionBound.range(List.of(PartitionBoundValue.of("2026-01-01")),
						List.of(PartitionBoundValue.maxValue()), "FOR VALUES FROM ('2026-01-01') TO (MAXVALUE)"));
		PartitionPlan plan = plan(monthly(1, null), parent(DataType.DATE), List.of(rest));
		assertTrue(plan.creates().isEmpty());
		assertEquals(1, count(plan, Code.COVERED_BY_UNBOUNDED_PARTITION));
		assertFalse(plan.hasErrors());
	}

	@Test
	void stopsTheWholeTableWhenAPeriodOverlapsPartOfAPartition() {
		PartitionPlan plan = plan(monthly(2, 1), parent(DataType.DATE),
				List.of(range("odd", "2027-01-15", "2027-02-15"), range("old", "2026-01-01", "2026-02-01")));
		assertTrue(plan.stopped());
		assertTrue(plan.creates().isEmpty());
		assertTrue(plan.expired().isEmpty());
		// the affected periods are reported: January and February
		assertEquals(List.of(LocalDateTime.of(2027, 1, 1, 0, 0), LocalDateTime.of(2027, 2, 1, 0, 0)),
				plan.issues().stream().filter(i -> i.code() == Code.OVERLAPPING_PARTITION)
						.map(PartitionPlanIssue::periodStart).toList());
	}

	@Test
	void stopsTheWholeTableWhenABoundCannotBeRead() {
		PartitionPlan plan = plan(monthly(1, 1), parent(DataType.DATE),
				List.of(range("bad", "2026-02-30", "2026-03-01"),
						new ExistingPartition("public", "unknown", PartitionBound.unknown("x")),
						range("old", "2026-01-01", "2026-02-01")));
		assertTrue(plan.stopped());
		assertTrue(plan.creates().isEmpty());
		assertTrue(plan.expired().isEmpty());
		assertEquals(2, count(plan, Code.UNREADABLE_BOUND));
	}

	@Test
	void doesNotReadBoundsWithTrailingText() {
		PartitionPlan plan = plan(monthly(0, null), parent(DataType.DATE),
				List.of(range("bad", "2026-12-01 xyz", "2027-01-01")));
		assertTrue(plan.stopped());
		assertEquals(1, count(plan, Code.UNREADABLE_BOUND));
	}

	@Test
	void reportsNameInUseByATableWithAnotherBound() {
		PartitionPlan plan = plan(monthly(0, null), parent(DataType.DATE),
				List.of(range("events_p202612", "2026-12-15", "2026-12-16")));
		// the partition of that name overlaps part of December: the table is stopped
		assertTrue(plan.stopped());
		PartitionPlan other = planner.plan(monthly(0, null), parent(DataType.DATE), List.of(),
				List.of("events_p202612"), null, PG, NOW);
		assertTrue(other.creates().isEmpty());
		assertEquals(1, count(other, Code.NAME_IN_USE));
	}

	@Test
	void checksNameLengthInBytesOfTheDatabaseEncoding() {
		String table = "イベント".repeat(5); // 20 characters, 60 bytes in UTF-8
		Table parent = parent(DataType.DATE);
		parent.setName(table);
		PartitionPolicy policy = new PartitionPolicy("p", null, table, PartitionInterval.MONTH, TOKYO, 0, null, null);
		PartitionPlan bytes = planner.plan(policy, parent, List.of(), List.of(), null, PG, NOW);
		assertEquals(1, count(bytes, Code.NAME_TOO_LONG));
		PartitionPlan characters = planner.plan(policy, parent, List.of(), List.of(), null,
				IdentifierLimit.characters(63), NOW);
		assertEquals(0, count(characters, Code.NAME_TOO_LONG));
		assertEquals(1, characters.creates().size());
	}

	@Test
	void doesNotGuessAnUnknownIdentifierLimit() {
		PartitionPlan plan = planner.plan(monthly(0, null), parent(DataType.DATE), List.of(), List.of(), null, null,
				NOW);
		assertEquals(1, count(plan, Code.IDENTIFIER_LIMIT_UNKNOWN));
		assertEquals(1, plan.creates().getFirst().preconditions().size());
		PartitionPlan noCharset = planner.plan(monthly(0, null), parent(DataType.DATE), List.of(), List.of(), null,
				new IdentifierLimit(null, 63, null), NOW);
		assertEquals(1, count(noCharset, Code.IDENTIFIER_LIMIT_UNKNOWN));
	}

	@Test
	void reportsDefaultPartitionAsPrecondition() {
		PartitionPlan plan = plan(monthly(0, null), parent(DataType.DATE),
				List.of(new ExistingPartition("public", "events_default", PartitionBound.defaultBound("DEFAULT"))));
		assertEquals(1, plan.creates().size());
		assertEquals(1, plan.creates().getFirst().preconditions().size());
		assertEquals(1, count(plan, Code.DEFAULT_PARTITION_PRESENT));
	}

	@Test
	void listsExpiredPartitions() {
		PartitionPlan plan = plan(monthly(0, 2), parent(DataType.DATE),
				List.of(range("events_p202609", "2026-09-01", "2026-10-01"),
						range("events_p202610", "2026-10-01", "2026-11-01"),
						range("events_p202611", "2026-11-01", "2026-12-01"),
						range("events_p202612", "2026-12-01", "2027-01-01"),
						range("events_2026h2", "2026-07-01", "2026-12-01")));
		// keep October and November; a partition across the boundary is kept
		assertEquals(LocalDate.of(2026, 10, 1), plan.retentionBoundary().value());
		assertEquals(List.of("events_p202609"), names(plan.expired()));
		assertTrue(plan.expired().getFirst().sql().isEmpty());
	}

	@Test
	void doesNotLookForExpiredPartitionsWithoutRetention() {
		PartitionPlan plan = plan(monthly(0, null), parent(DataType.DATE),
				List.of(range("events_p202001", "2020-01-01", "2020-02-01")));
		assertNull(plan.retentionBoundary());
		assertTrue(plan.expired().isEmpty());
	}

	@Test
	void rejectsUnsupportedKeys() {
		assertEquals(Code.UNSUPPORTED_KEY,
				plan(monthly(0, null), parent(DataType.VARCHAR), List.of()).issues().getFirst().code());
		Table list = parent(DataType.DATE);
		list.getPartitioning().setPartitioningType("LIST");
		PartitionPlan plan = plan(monthly(0, null), list, List.of());
		assertEquals(Code.NOT_RANGE_PARTITIONED, plan.issues().getFirst().code());
		assertTrue(plan.stopped());
		// an expression key is named as such
		Table expression = parent(DataType.DATE);
		expression.getPartitioning().getPartitioningColumns().clear();
		expression.getPartitioning().getPartitioningColumns().addExpression("date_trunc('month', created)");
		plan = plan(monthly(0, null), expression, List.of());
		assertEquals(Code.UNSUPPORTED_KEY, plan.issues().getFirst().code());
		assertTrue(plan.issues().getFirst().message().contains("is an expression"), plan.issues().getFirst().message());
		assertTrue(plan.stopped());
	}

	@Test
	void validatesThePolicy() {
		assertThrows(IllegalArgumentException.class, () -> monthly(-1, null));
		assertThrows(IllegalArgumentException.class, () -> monthly(1, 0));
		assertThrows(IllegalArgumentException.class, () -> new PartitionPolicy("p", null, "events",
				PartitionInterval.MONTH, TOKYO, 1, -1, null));
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionPolicy(" ", null, "events", PartitionInterval.DAY, TOKYO, 1, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionPolicy("p", null, "events", PartitionInterval.DAY, TOKYO, 1, null, "{table}"));
		assertThrows(IllegalArgumentException.class, () -> new PartitionPolicy("p", null, "events",
				PartitionInterval.DAY, TOKYO, 1, null, "{table}_{start:yyyyMMdd}_{end}"));
		new PartitionPolicy("p", null, "events", PartitionInterval.DAY, TOKYO, 1, 30, null);
	}

	@Test
	void alignsPeriodsOnTheCalendar() {
		assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0),
				PartitionInterval.MONTH.floor(LocalDateTime.of(2026, 12, 31, 23, 59)));
		assertEquals(LocalDateTime.of(2027, 2, 1, 0, 0),
				PartitionInterval.MONTH.plus(LocalDateTime.of(2027, 1, 1, 0, 0), 1));
		assertEquals(LocalDateTime.of(2026, 12, 5, 0, 0),
				PartitionInterval.DAY.floor(LocalDateTime.of(2026, 12, 5, 23, 59)));
	}

	@Test
	void formatsNames() {
		PartitionPolicy policy = new PartitionPolicy("p", null, "events", PartitionInterval.DAY, TOKYO, 0, null,
				"p_{start:yyyy_MM_dd}_{table}");
		assertEquals("p_2026_12_05_events", policy.partitionName(LocalDateTime.of(2026, 12, 5, 0, 0)));
	}

	private static PartitionPolicy expiring(Integer maxPerRun) {
		return new PartitionPolicy("events-monthly", null, "events", PartitionInterval.MONTH, TOKYO, 0,
				2, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, maxPerRun));
	}

	private static PartitionDdlFactory detachingFactory(boolean detach) {
		return new PartitionDdlFactory() {
			@Override
			public java.util.Set<PartitionOperation> supportedOperations() {
				return detach ? java.util.EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.DETACH)
						: java.util.EnumSet.of(PartitionOperation.CREATE_RANGE);
			}

			@Override
			public List<com.sqlapp.data.db.sql.SqlOperation> createPartition(Table parent, Table partition,
					PartitionBound bound) {
				return List.of(new com.sqlapp.data.db.sql.SqlOperation("CREATE " + partition.getName(),
						com.sqlapp.data.db.sql.SqlType.ADD_PARTITION));
			}

			@Override
			public List<com.sqlapp.data.db.sql.SqlOperation> detachPartition(Table parent, Table partition,
					DetachMode mode) {
				return List.of(new com.sqlapp.data.db.sql.SqlOperation("DETACH " + partition.getName() + " " + mode,
						com.sqlapp.data.db.sql.SqlType.ALTER));
			}
		};
	}

	private static List<ExistingPartition> oldPartitions() {
		return List.of(range("events_p202609", "2026-09-01", "2026-10-01"),
				range("events_p202607", "2026-07-01", "2026-08-01"),
				range("events_p202608", "2026-08-01", "2026-09-01"),
				range("events_p202610", "2026-10-01", "2026-11-01"),
				range("events_p202611", "2026-11-01", "2026-12-01"),
				range("events_p202612", "2026-12-01", "2027-01-01"));
	}

	@Test
	void plansTheOldestExpiredPartitionsUpToTheLimit() {
		PartitionPlan plan = planner.plan(expiring(2), parent(DataType.DATE), oldPartitions(), List.of(),
				detachingFactory(true), PG, NOW);
		assertEquals(List.of("events_p202607", "events_p202608"), names(plan.detaches()));
		assertEquals(1, plan.expiryDeferred());
		assertEquals("DETACH events_p202607 NORMAL", plan.detaches().getFirst().sql().getFirst().getSqlText());
		assertTrue(plan.detaches().getFirst().isReady());
		assertEquals(PartitionPrecondition.Status.ENFORCED_BY_DDL,
				plan.detaches().getFirst().preconditions().getFirst().status());
	}

	@Test
	void detachesOnePartitionByDefault() {
		PartitionPlan plan = planner.plan(expiring(null), parent(DataType.DATE), oldPartitions(), List.of(),
				detachingFactory(true), PG, NOW);
		assertEquals(List.of("events_p202607"), names(plan.detaches()));
		assertEquals(2, plan.expiryDeferred());
	}

	@Test
	void doesNotDetachWithoutAnExpiryOperation() {
		PartitionPlan plan = planner.plan(monthly(0, 2), parent(DataType.DATE), oldPartitions(), List.of(),
				detachingFactory(true), PG, NOW);
		assertEquals(3, plan.expired().size());
		assertTrue(plan.detaches().isEmpty());
		assertEquals(0, plan.expiryDeferred());
	}

	@Test
	void aPartitionFromMinValueIsOnlyReported() {
		List<ExistingPartition> partitions = List.of(new ExistingPartition("public", "events_old",
				PartitionBound.range(List.of(PartitionBoundValue.minValue()),
						List.of(PartitionBoundValue.of("2026-09-01")), "FOR VALUES FROM (MINVALUE) TO ('2026-09-01')")),
				range("events_p202609", "2026-09-01", "2026-10-01"),
				range("events_p202610", "2026-10-01", "2026-11-01"),
				range("events_p202611", "2026-11-01", "2026-12-01"),
				range("events_p202612", "2026-12-01", "2027-01-01"));
		PartitionPlan plan = planner.plan(expiring(5), parent(DataType.DATE), partitions, List.of(),
				detachingFactory(true), PG, NOW);
		assertEquals(List.of("events_p202609"), names(plan.detaches()));
		assertEquals(1, count(plan, Code.EXPIRED_NOT_AUTOMATIC));
	}

	@Test
	void aDialectThatCannotDetachIsAnError() {
		PartitionPlan plan = planner.plan(expiring(1), parent(DataType.DATE), oldPartitions(), List.of(),
				detachingFactory(false), PG, NOW);
		assertEquals(1, count(plan, Code.UNSUPPORTED_OPERATION));
	}

	@Test
	void anExpiryNeedsARetention() {
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionPolicy("p", null, "events", PartitionInterval.MONTH, TOKYO, 1, null, null,
						new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, null)));
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 0));
	}

	@Test
	void foreignAndPartitionedPartitionsAreOnlyReported() {
		List<ExistingPartition> partitions = List.of(new ExistingPartition("public", "events_p202607",
				range("events_p202607", "2026-07-01", "2026-08-01").bound(), ExistingPartition.Kind.FOREIGN_TABLE),
				new ExistingPartition("public", "events_p202608",
						range("events_p202608", "2026-08-01", "2026-09-01").bound(),
						ExistingPartition.Kind.PARTITIONED_TABLE),
				range("events_p202609", "2026-09-01", "2026-10-01"),
				range("events_p202610", "2026-10-01", "2026-11-01"),
				range("events_p202611", "2026-11-01", "2026-12-01"),
				new ExistingPartition("public", "events_p202612",
						range("events_p202612", "2026-12-01", "2027-01-01").bound(),
						ExistingPartition.Kind.FOREIGN_TABLE));
		PartitionPlan plan = planner.plan(expiring(5), parent(DataType.DATE), partitions, List.of(),
				detachingFactory(true), PG, NOW);
		assertEquals(List.of("events_p202609"), names(plan.detaches()));
		assertEquals(2, count(plan, Code.EXPIRED_NOT_AUTOMATIC));
		assertEquals(3, plan.expired().size());
		// a foreign table holds its period: it is not created again
		assertTrue(plan.creates().isEmpty(), names(plan.creates()).toString());
	}

	private static PartitionPolicy concurrentPolicy() {
		return new PartitionPolicy("events-monthly", null, "events", PartitionInterval.MONTH, TOKYO, 0,
				2, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.CONCURRENTLY, null));
	}

	private static PartitionDdlFactory concurrentFactory(boolean concurrent) {
		PartitionDdlFactory base = detachingFactory(true);
		return new PartitionDdlFactory() {
			@Override
			public java.util.Set<PartitionOperation> supportedOperations() {
				java.util.Set<PartitionOperation> operations = java.util.EnumSet.copyOf(base.supportedOperations());
				if (concurrent) {
					operations.add(PartitionOperation.DETACH_CONCURRENTLY);
				}
				return operations;
			}

			@Override
			public List<com.sqlapp.data.db.sql.SqlOperation> createPartition(Table parent, Table partition,
					PartitionBound bound) {
				return base.createPartition(parent, partition, bound);
			}

			@Override
			public List<com.sqlapp.data.db.sql.SqlOperation> detachPartition(Table parent, Table partition,
					DetachMode mode) {
				return base.detachPartition(parent, partition, mode);
			}

			@Override
			public boolean requiresNoTransaction(DetachMode mode) {
				return mode != DetachMode.NORMAL;
			}
		};
	}

	@Test
	void plansAConcurrentDetachOutsideATransaction() {
		PartitionPlan plan = planner.plan(concurrentPolicy(), parent(DataType.DATE), oldPartitions(), List.of(),
				concurrentFactory(true), PG, NOW);
		assertEquals("DETACH events_p202607 CONCURRENTLY", plan.detaches().getFirst().sql().getFirst().getSqlText());
		assertFalse(plan.detaches().getFirst().transactional());
		assertTrue(plan.issues().stream().noneMatch(i -> i.severity() == PartitionPlanIssue.Severity.ERROR));
	}

	@Test
	void aConcurrentDetachNeedsADatabaseThatCanDoIt() {
		PartitionPlan plan = planner.plan(concurrentPolicy(), parent(DataType.DATE), oldPartitions(), List.of(),
				concurrentFactory(false), PG, NOW);
		assertEquals(1, count(plan, Code.UNSUPPORTED_OPERATION));
	}

	@Test
	void aConcurrentDetachIsAnErrorWithADefaultPartition() {
		List<ExistingPartition> partitions = new java.util.ArrayList<>(oldPartitions());
		partitions.add(new ExistingPartition("public", "events_default", PartitionBound.defaultBound("DEFAULT")));
		PartitionPlan plan = planner.plan(concurrentPolicy(), parent(DataType.DATE), partitions, List.of(),
				concurrentFactory(true), PG, NOW);
		assertEquals(1, count(plan, Code.CONCURRENT_DETACH_WITH_DEFAULT));
		PartitionPlan normal = planner.plan(expiring(1), parent(DataType.DATE), partitions, List.of(),
				concurrentFactory(true), PG, NOW);
		assertEquals(0, count(normal, Code.CONCURRENT_DETACH_WITH_DEFAULT));
	}

	private static List<ExistingPartition> withPending() {
		List<ExistingPartition> partitions = new java.util.ArrayList<>();
		for (ExistingPartition partition : oldPartitions()) {
			partitions.add(new ExistingPartition(partition.schemaName(), partition.name(), partition.bound(),
					ExistingPartition.Kind.TABLE, partition.name().equals("events_p202607")));
		}
		return partitions;
	}

	private static PartitionPolicy finalizing(int maxPerRun) {
		return new PartitionPolicy("events-monthly", null, "events", PartitionInterval.MONTH, TOKYO, 0,
				2, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.CONCURRENTLY, maxPerRun, true));
	}

	@Test
	void aPendingDetachBlocksNewDetachesUnlessItIsFinished() {
		PartitionPlan plan = planner.plan(concurrentPolicy(), parent(DataType.DATE), withPending(), List.of(),
				concurrentFactory(true), PG, NOW);
		assertTrue(plan.finalizes().isEmpty());
		assertTrue(plan.detaches().isEmpty());
		assertEquals(2, plan.expiryDeferred());
		assertEquals(1, count(plan, Code.DETACH_PENDING));
	}

	@Test
	void plansTheFinishFirstAndCountsIt() {
		PartitionPlan one = planner.plan(finalizing(1), parent(DataType.DATE), withPending(), List.of(),
				concurrentFactory(true), PG, NOW);
		assertEquals(List.of("events_p202607"), names(one.finalizes()));
		assertEquals("DETACH events_p202607 FINALIZE", one.finalizes().getFirst().sql().getFirst().getSqlText());
		assertFalse(one.finalizes().getFirst().transactional());
		assertEquals(PartitionPrecondition.Status.UNCONFIRMED,
				one.finalizes().getFirst().preconditions().getFirst().status());
		assertTrue(one.detaches().isEmpty());
		assertEquals(2, one.expiryDeferred());
		PartitionPlan three = planner.plan(finalizing(3), parent(DataType.DATE), withPending(), List.of(),
				concurrentFactory(true), PG, NOW);
		assertEquals(List.of("events_p202608", "events_p202609"), names(three.detaches()));
		assertEquals(0, three.expiryDeferred());
	}

	@Test
	void theFinishNeedsADatabaseThatCanDoIt() {
		PartitionPlan plan = planner.plan(finalizing(1), parent(DataType.DATE), withPending(), List.of(),
				concurrentFactory(false), PG, NOW);
		assertTrue(count(plan, Code.UNSUPPORTED_OPERATION) >= 1);
	}

	@Test
	void aPolicyCannotAskForFinalizeAsItsAction() {
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionExpiry(PartitionExpiry.Action.FINALIZE, PartitionExpiry.Mode.NORMAL, null));
	}
}
