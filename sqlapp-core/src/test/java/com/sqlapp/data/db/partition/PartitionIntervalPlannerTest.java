package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Table;

/**
 * HOUR and YEAR intervals. See {@code docs/development/partition-intervals.md}.
 */
class PartitionIntervalPlannerTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	/** 2026-12-05 10:20 in Tokyo. */
	private static final Instant NOW = Instant.parse("2026-12-05T01:20:00Z");
	private static final IdentifierLimit PG = IdentifierLimit.bytes(63, StandardCharsets.UTF_8);

	private static Table parent(DataType keyType) {
		Table table = new Table("events");
		table.setSchemaName("public");
		table.getColumns().add(new Column("created").setDataType(keyType));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType("RANGE");
		table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created"));
		return table;
	}

	private static PartitionPolicy policy(PartitionInterval interval, ZoneId zone, int ahead, Integer retention,
			String nameTemplate, Integer maxPartitions) {
		return new PartitionPolicy("events", null, "events", interval, zone, ahead, retention, nameTemplate, null,
				null, maxPartitions);
	}

	private static PartitionPlan plan(PartitionPolicy policy, DataType keyType, PartitionDdlFactory factory,
			List<ExistingPartition> partitions) {
		return new PartitionPlanner().plan(policy, parent(keyType), partitions, List.of(), factory, PG, NOW);
	}

	private static List<String> names(PartitionPlan plan) {
		return plan.creates().stream().map(PlannedPartition::name).toList();
	}

	private static long count(PartitionPlan plan, Code code) {
		return plan.issues().stream().filter(i -> i.code() == code).count();
	}

	private static PartitionDdlFactory factory(Integer warning) {
		return new PartitionDdlFactory() {
			@Override
			public Integer manyPartitionsWarning() {
				return warning;
			}

			@Override
			public java.util.Set<PartitionOperation> supportedOperations() {
				return java.util.EnumSet.of(PartitionOperation.CREATE_RANGE);
			}

			@Override
			public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
				return List.of();
			}

			@Override
			public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
				return List.of();
			}
		};
	}

	@Test
	void floorsAndAddsHoursAndYears() {
		LocalDateTime time = LocalDateTime.of(2028, 2, 29, 23, 59, 59, 999_999_000);
		assertEquals(LocalDateTime.of(2028, 2, 29, 23, 0), PartitionInterval.HOUR.floor(time));
		assertEquals(LocalDateTime.of(2028, 3, 1, 0, 0), PartitionInterval.HOUR.plus(LocalDateTime.of(2028, 2, 29, 23, 0), 1));
		assertEquals(LocalDateTime.of(2028, 1, 1, 0, 0), PartitionInterval.YEAR.floor(time));
		assertEquals(LocalDateTime.of(2027, 4, 1, 0, 0), PartitionInterval.year(4).floor(time));
		assertEquals(LocalDateTime.of(2028, 4, 1, 0, 0),
				PartitionInterval.year(4).floor(LocalDateTime.of(2028, 4, 1, 0, 0)));
		assertEquals(LocalDateTime.of(2027, 4, 1, 0, 0),
				PartitionInterval.year(4).floor(LocalDateTime.of(2028, 3, 31, 23, 59)));
		assertEquals(LocalDateTime.of(2029, 4, 1, 0, 0), PartitionInterval.year(4).plus(LocalDateTime.of(2027, 4, 1, 0, 0), 2));
		assertEquals("PT168H", PartitionInterval.HOUR.retentionText(168));
		assertEquals("P7Y", PartitionInterval.YEAR.retentionText(7));
		assertEquals("P12M", PartitionInterval.MONTH.retentionText(12));
		assertEquals("YEAR/4", PartitionInterval.year(4).toString());
		assertEquals(PartitionInterval.YEAR, PartitionInterval.year(1));
		assertThrows(IllegalArgumentException.class, () -> PartitionInterval.year(13));
		assertThrows(IllegalArgumentException.class, () -> new PartitionInterval(PartitionInterval.Unit.MONTH, 4));
	}

	@Test
	void plansHoursOfLocalTime() {
		PartitionPlan plan = plan(policy(PartitionInterval.HOUR, TOKYO, 2, 24, null, null), DataType.TIMESTAMP, null,
				List.of());
		assertFalse(plan.stopped(), plan.issues().toString());
		assertEquals(List.of("events_p2026120510", "events_p2026120511", "events_p2026120512"), names(plan));
		assertEquals(LocalDateTime.of(2026, 12, 5, 10, 0), plan.creates().get(0).bound().lower().get(0).value());
		assertEquals(LocalDateTime.of(2026, 12, 5, 11, 0), plan.creates().get(0).bound().upper().get(0).value());
		assertEquals(LocalDateTime.of(2026, 12, 4, 10, 0), plan.retentionBoundary().value());
	}

	@Test
	void anHourOfATimestampWithTimeZoneNeedsAZoneWithoutOffsetChanges() {
		for (String zone : List.of("Asia/Tokyo", "UTC", "Asia/Kolkata")) {
			PartitionPlan plan = plan(policy(PartitionInterval.HOUR, ZoneId.of(zone), 1, null, null, null),
					DataType.TIMESTAMP_WITH_TIMEZONE, null, List.of());
			assertEquals(0, count(plan, Code.TIME_ZONE_NOT_FIXED), zone);
			assertFalse(plan.stopped(), zone + plan.issues());
		}
		PartitionPlan kolkata = plan(policy(PartitionInterval.HOUR, ZoneId.of("Asia/Kolkata"), 0, null, null, null),
				DataType.TIMESTAMP_WITH_TIMEZONE, null, List.of());
		assertEquals(OffsetDateTime.of(2026, 12, 5, 6, 0, 0, 0, ZoneOffset.ofHoursMinutes(5, 30)),
				kolkata.creates().get(0).bound().lower().get(0).value());
		PartitionPlan newYork = plan(policy(PartitionInterval.HOUR, ZoneId.of("America/New_York"), 1, null, null, null),
				DataType.TIMESTAMP_WITH_TIMEZONE, null, List.of());
		assertTrue(newYork.stopped());
		assertEquals(1, count(newYork, Code.TIME_ZONE_NOT_FIXED));
		// a local date-time key may use a zone with daylight saving time
		PartitionPlan local = plan(policy(PartitionInterval.HOUR, ZoneId.of("America/New_York"), 1, null, null, null),
				DataType.TIMESTAMP, null, List.of());
		assertFalse(local.stopped(), local.issues().toString());
		// DAY keeps working in New York
		PartitionPlan daily = plan(policy(PartitionInterval.DAY, ZoneId.of("America/New_York"), 1, null, null, null),
				DataType.TIMESTAMP_WITH_TIMEZONE, null, List.of());
		assertFalse(daily.stopped(), daily.issues().toString());
	}

	@Test
	void anHourNeedsADateTimeKey() {
		PartitionPlan plan = plan(policy(PartitionInterval.HOUR, TOKYO, 1, null, null, null), DataType.DATE, null,
				List.of());
		assertTrue(plan.stopped());
		assertEquals(1, count(plan, Code.UNSUPPORTED_KEY));
	}

	@Test
	void plansFiscalYears() {
		PartitionPlan plan = plan(policy(PartitionInterval.year(4), TOKYO, 1, 7, null, null), DataType.DATE, null,
				List.of(new ExistingPartition("public", "events_p2018",
						PartitionBound.range(List.of(PartitionBoundValue.of("2018-04-01")),
								List.of(PartitionBoundValue.of("2019-04-01")), null))));
		assertFalse(plan.stopped(), plan.issues().toString());
		assertEquals(List.of("events_p2026", "events_p2027"), names(plan));
		assertEquals(LocalDate.of(2026, 4, 1), plan.creates().get(0).bound().lower().get(0).value());
		assertEquals(LocalDate.of(2027, 4, 1), plan.creates().get(0).bound().upper().get(0).value());
		assertEquals(LocalDate.of(2019, 4, 1), plan.retentionBoundary().value());
		assertEquals(List.of("events_p2018"), plan.expired().stream().map(PlannedPartition::name).toList());
	}

	@Test
	void aTemplateMustTellThePeriodsApart() {
		PartitionPlan plan = plan(policy(PartitionInterval.HOUR, TOKYO, 2, null, "{table}_p{start:yyyyMMdd}", null),
				DataType.TIMESTAMP, null, List.of());
		assertTrue(plan.stopped());
		assertEquals(1, count(plan, Code.NAME_IN_USE));
	}

	@Test
	void manyPartitionsWarnByTheDialectOrStopByThePolicy() {
		PartitionPolicy hourly = policy(PartitionInterval.HOUR, TOKYO, 24, 24 * 60, null, null);
		PartitionPlan warned = plan(hourly, DataType.TIMESTAMP, factory(1000), List.of());
		assertEquals(1, count(warned, Code.MANY_PARTITIONS));
		assertFalse(warned.hasErrors(), warned.issues().toString());
		assertFalse(warned.stopped());
		assertEquals(0, count(plan(hourly, DataType.TIMESTAMP, factory(null), List.of()), Code.MANY_PARTITIONS));
		PartitionPlan stopped = plan(policy(PartitionInterval.HOUR, TOKYO, 24, 168, null, 100), DataType.TIMESTAMP,
				factory(null), List.of());
		assertTrue(stopped.stopped());
		assertTrue(stopped.hasErrors());
		assertEquals(1, count(stopped, Code.MANY_PARTITIONS));
		assertThrows(IllegalArgumentException.class,
				() -> policy(PartitionInterval.HOUR, TOKYO, 1, null, null, 0));
	}
}
