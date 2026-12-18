package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Planning a table whose key is one expression, with a resolver standing in for
 * the database. See {@code docs/development/partition-expression-keys.md}.
 */
class PartitionExpressionKeyPlannerTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	/** 2026-12-05 10:00 in Tokyo. */
	private static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");
	private static final IdentifierLimit PG = IdentifierLimit.bytes(63, StandardCharsets.UTF_8);

	private static Table parent(DataType type) {
		Table table = new Table("events");
		table.setSchemaName("public");
		table.getColumns().add(new Column("created").setDataType(type));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType("RANGE");
		table.getPartitioning().getPartitioningColumns().addExpression("date_trunc('month', created)");
		return table;
	}

	private static PartitionPolicy policy(PartitionInterval interval, ZoneId zone, int ahead, Integer retentionMonths) {
		return new PartitionPolicy("events-monthly", null, "events", interval, zone, ahead,
				retentionMonths, null);
	}

	private static PartitionKey local(PartitionInterval unit, ZoneId zone) {
		return new PartitionKey(PartitionKey.Kind.EXPRESSION, "created", "timestamp without time zone",
				LocalDateTime.class, "pg_catalog.date_trunc(text,timestamp without time zone)", unit, zone,
				"timestamp_ops");
	}

	private static PartitionKey zoned(PartitionInterval unit, ZoneId zone) {
		return new PartitionKey(PartitionKey.Kind.EXPRESSION, "created", "timestamp with time zone",
				OffsetDateTime.class, "pg_catalog.date_trunc(text,timestamp with time zone,text)", unit, zone,
				"timestamptz_ops");
	}

	/** A resolver that truncates in the zone of the key, as the server does. */
	private static class Resolver implements PartitionKey.Resolver {
		final PartitionKey key;
		final UnaryOperator<Instant> change;
		final List<List<Instant>> calls = new ArrayList<>();

		Resolver(PartitionKey key) {
			this(key, UnaryOperator.identity());
		}

		Resolver(PartitionKey key, UnaryOperator<Instant> change) {
			this.key = key;
			this.change = change;
		}

		@Override
		public PartitionKey resolve(Table parent) {
			return key;
		}

		@Override
		public List<Instant> truncate(PartitionKey key, List<Instant> values) {
			calls.add(values);
			return values.stream().map(v -> {
				ZonedDateTime time = v.atZone(key.timeZone()).truncatedTo(ChronoUnit.DAYS);
				if (key.unit().unit() == PartitionInterval.Unit.MONTH) {
					time = time.withDayOfMonth(1);
				}
				return change.apply(time.toInstant());
			}).toList();
		}
	}

	private static ExistingPartition range(String name, String lower, String upper) {
		return new ExistingPartition("public", name, PartitionBound.range(List.of(PartitionBoundValue.of(lower)),
				List.of(PartitionBoundValue.of(upper)), "FOR VALUES FROM ('" + lower + "') TO ('" + upper + "')"));
	}

	private static PartitionPlan plan(PartitionPolicy policy, Table parent, List<ExistingPartition> partitions,
			PartitionKey.Resolver keys) {
		return new PartitionPlanner().plan(policy, parent, partitions, List.of(), null, PG, NOW, null, keys);
	}

	private static long count(PartitionPlan plan, Code code) {
		return plan.issues().stream().filter(i -> i.code() == code).count();
	}

	@Test
	void plansLocalBoundsOfTheKeyValue() {
		PartitionPlan plan = plan(policy(PartitionInterval.MONTH, TOKYO, 2, null), parent(DataType.TIMESTAMP),
				List.of(), new Resolver(local(PartitionInterval.MONTH, null)));
		assertFalse(plan.stopped(), plan.issues().toString());
		assertEquals(List.of("events_p202612", "events_p202701", "events_p202702"),
				plan.creates().stream().map(PlannedPartition::name).toList());
		assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), plan.creates().get(0).bound().lower().get(0).value());
		assertEquals(LocalDateTime.of(2027, 1, 1, 0, 0), plan.creates().get(0).bound().upper().get(0).value());
		assertTrue(plan.key().isExpression());
		assertEquals("created", plan.keyColumn());
	}

	@Test
	void anExistingAlignedPartitionIsKept() {
		PartitionPlan plan = plan(policy(PartitionInterval.MONTH, TOKYO, 1, null), parent(DataType.TIMESTAMP),
				List.of(range("events_p202612", "2026-12-01 00:00:00", "2027-01-01 00:00:00")),
				new Resolver(local(PartitionInterval.MONTH, null)));
		assertEquals(List.of("events_p202701"), plan.creates().stream().map(PlannedPartition::name).toList());
	}

	@Test
	void aBoundNotAtTheStartOfAPeriodStopsTheTable() {
		PartitionPlan plan = plan(policy(PartitionInterval.MONTH, TOKYO, 1, null), parent(DataType.TIMESTAMP),
				List.of(range("events_p202612", "2026-12-01 00:00:01", "2027-01-01 00:00:00")),
				new Resolver(local(PartitionInterval.MONTH, null)));
		assertTrue(plan.stopped());
		assertEquals(1, count(plan, Code.BOUND_NOT_ALIGNED));
		assertTrue(plan.creates().isEmpty());
	}

	@Test
	void theUnitOfTheKeyMustBeTheInterval() {
		PartitionPlan plan = plan(policy(PartitionInterval.DAY, TOKYO, 1, null), parent(DataType.TIMESTAMP),
				List.of(), new Resolver(local(PartitionInterval.MONTH, null)));
		assertTrue(plan.stopped());
		assertEquals(1, count(plan, Code.KEY_UNIT_MISMATCH));
	}

	@Test
	void theZoneOfTheKeyMustBeTheZoneOfThePolicy() {
		PartitionPlan plan = plan(policy(PartitionInterval.MONTH, TOKYO, 1, null),
				parent(DataType.TIMESTAMP_WITH_TIMEZONE), List.of(),
				new Resolver(local(PartitionInterval.MONTH, ZoneId.of("America/New_York"))));
		assertTrue(plan.stopped());
		assertEquals(1, count(plan, Code.KEY_TIME_ZONE_MISMATCH));
	}

	@Test
	void anUnsupportedKeyStopsTheTableWithTheReason() {
		PartitionKey.Resolver keys = new Resolver(null) {
			@Override
			public PartitionKey resolve(Table parent) {
				throw new PartitionKey.UnsupportedKeyException("the unit is 'year'");
			}
		};
		PartitionPlan plan = plan(policy(PartitionInterval.MONTH, TOKYO, 1, null), parent(DataType.TIMESTAMP),
				List.of(), keys);
		assertTrue(plan.stopped());
		assertTrue(plan.issues().getFirst().message().contains("the unit is 'year'"),
				plan.issues().getFirst().message());
	}

	@Test
	void theDatabaseComputesTheBoundsAndTheRetentionBoundaryOfTheZonedForm() {
		Resolver keys = new Resolver(zoned(PartitionInterval.MONTH, TOKYO));
		PartitionPlan plan = plan(policy(PartitionInterval.MONTH, TOKYO, 1, 3),
				parent(DataType.TIMESTAMP_WITH_TIMEZONE),
				List.of(range("events_p202608", "2026-07-31 15:00:00+00", "2026-08-31 15:00:00+00")), keys);
		assertFalse(plan.stopped(), plan.issues().toString());
		PartitionBound december = plan.creates().get(0).bound();
		assertEquals(OffsetDateTime.of(2026, 11, 30, 15, 0, 0, 0, ZoneOffset.UTC), december.lower().get(0).value());
		assertEquals(OffsetDateTime.of(2026, 12, 31, 15, 0, 0, 0, ZoneOffset.UTC), december.upper().get(0).value());
		assertEquals(OffsetDateTime.of(2026, 8, 31, 15, 0, 0, 0, ZoneOffset.UTC), plan.retentionBoundary().value());
		assertEquals(List.of("events_p202608"), plan.expired().stream().map(PlannedPartition::name).toList());
		// the instants sent are inside the periods: the 15th in Tokyo
		assertTrue(keys.calls.getLast().contains(Instant.parse("2026-12-14T15:00:00Z")), keys.calls.toString());
	}

	@Test
	void anExistingZonedBoundIsCheckedByTheDatabase() {
		PartitionPlan plan = plan(policy(PartitionInterval.MONTH, TOKYO, 1, null),
				parent(DataType.TIMESTAMP_WITH_TIMEZONE),
				List.of(range("events_p202612", "2026-12-01 00:00:00+00", "2026-12-31 15:00:00+00")),
				new Resolver(zoned(PartitionInterval.MONTH, TOKYO)));
		assertTrue(plan.stopped());
		assertEquals(1, count(plan, Code.BOUND_NOT_ALIGNED));
	}

	@Test
	void computedBoundsThatRepeatStopTheTable() {
		Resolver keys = new Resolver(zoned(PartitionInterval.MONTH, TOKYO), v -> Instant.EPOCH);
		PartitionPlan plan = plan(policy(PartitionInterval.MONTH, TOKYO, 1, null),
				parent(DataType.TIMESTAMP_WITH_TIMEZONE), List.of(), keys);
		assertTrue(plan.stopped());
		assertEquals(1, count(plan, Code.KEY_BOUNDS_INVALID));
	}

	@Test
	void theFingerprintFollowsTheKey() {
		PartitionKey month = local(PartitionInterval.MONTH, TOKYO);
		assertEquals(month.fingerprint(), local(PartitionInterval.MONTH, TOKYO).fingerprint());
		assertNotEquals(month.fingerprint(), local(PartitionInterval.DAY, TOKYO).fingerprint());
		assertNotEquals(month.fingerprint(), local(PartitionInterval.MONTH, ZoneId.of("UTC")).fingerprint());
		assertNotEquals(month.fingerprint(), zoned(PartitionInterval.MONTH, TOKYO).fingerprint());
		assertEquals("created\njava.time.LocalDate",
				PartitionKey.column("created", java.time.LocalDate.class).fingerprint());
	}
}
