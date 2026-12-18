package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Table;

/**
 * Plans on a database whose RANGE partitions have upper bounds only, as MySQL.
 * See {@code docs/development/partition-mysql.md}.
 */
class PartitionUpperBoundsPlannerTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	/** 2026-12-05 10:20 in Tokyo. */
	private static final Instant NOW = Instant.parse("2026-12-05T01:20:00Z");

	private static Table parent() {
		Table table = new Table("orders");
		table.setSchemaName("shop");
		table.getColumns().add(new Column("created").setDataType(DataType.DATE));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.RangeColumns);
		table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created"));
		return table;
	}

	private static PartitionPolicy policy(int ahead, Integer retention, DefaultRowMovePolicy move) {
		return new PartitionPolicy("orders", "shop", "orders", PartitionInterval.MONTH, TOKYO, ahead, retention, null,
				null, move, null);
	}

	/** Upper bounds only; the SQL names what was asked. */
	private static final PartitionDdlFactory FACTORY = new PartitionDdlFactory() {
		@Override
		public java.util.Set<PartitionOperation> supportedOperations() {
			return java.util.EnumSet.of(PartitionOperation.CREATE_RANGE,
					PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS);
		}

		@Override
		public boolean upperBoundsOnly() {
			return true;
		}

		@Override
		public boolean isCreateTransactional() {
			return false;
		}

		@Override
		public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
			return List.of(new SqlOperation("ADD " + partition.getName() + " < " + bound.upper().get(0)));
		}

		@Override
		public List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
				String unbounded) {
			return List.of(new SqlOperation("SPLIT " + unbounded + " " + partition.getName() + " < "
					+ bound.upper().get(0)));
		}

		@Override
		public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
			throw new IllegalArgumentException("no detach");
		}
	};

	/** Partitions by month up to the given months, the lowest without a lower bound. */
	private static List<ExistingPartition> months(String... uppers) {
		List<ExistingPartition> result = new ArrayList<>();
		PartitionBoundValue lower = PartitionBoundValue.minValue();
		for (String upper : uppers) {
			PartitionBoundValue value = upper.equals("MAXVALUE") ? PartitionBoundValue.maxValue()
					: PartitionBoundValue.of(upper);
			// a partition is named after the month it holds, the one before its upper bound
			String name = upper.equals("MAXVALUE") ? "pmax"
					: "orders_p" + LocalDate.parse(upper).minusMonths(1).toString().substring(0, 7).replace("-", "");
			result.add(new ExistingPartition("shop", name, PartitionBound.range(List.of(lower), List.of(value),
					"VALUES LESS THAN (" + upper + ")")));
			lower = value;
		}
		return result;
	}

	private static PartitionPlan plan(PartitionPolicy policy, List<ExistingPartition> partitions,
			DefaultPartitionRows.Reader rows) {
		return new PartitionPlanner().plan(policy, parent(), partitions, List.of(), FACTORY,
				IdentifierLimit.characters(64), NOW, rows);
	}

	private static DefaultPartitionRows.Reader rows(long count) {
		return new DefaultPartitionRows.Reader() {
			@Override
			public DefaultPartitionRows.Facts facts(Table parent, ExistingPartition defaultPartition) {
				throw new AssertionError("no facts on upper bounds only");
			}

			@Override
			public List<Long> count(Table parent, ExistingPartition defaultPartition, PartitionKey key,
					List<PartitionBound> bounds, long limit) {
				return bounds.stream().map(b -> Math.min(count, limit)).toList();
			}
		};
	}

	private static List<String> names(PartitionPlan plan) {
		return plan.creates().stream().map(PlannedPartition::name).toList();
	}

	private static boolean has(PartitionPlan plan, Code code) {
		return plan.issues().stream().anyMatch(i -> i.code() == code);
	}

	@Test
	void addsAboveTheHighestBound() {
		PartitionPlan plan = plan(policy(2, null, null), months("2026-12-01", "2027-01-01"), null);
		assertFalse(plan.stopped(), plan.issues()::toString);
		assertEquals(List.of("orders_p202701", "orders_p202702"), names(plan), plan.issues()::toString);
		assertEquals("ADD orders_p202701 < 2027-02-01", plan.creates().get(0).sql().get(0).getSqlText());
		assertFalse(plan.creates().get(0).transactional());
		assertTrue(plan.issues().isEmpty(), plan.issues()::toString);
	}

	@Test
	void createsTheMissingPeriodsBelowTheCurrentOne() {
		PartitionPlan plan = plan(policy(1, null, null), months("2026-09-01", "2026-10-01"), null);
		assertFalse(plan.stopped(), plan.issues()::toString);
		assertEquals(List.of("orders_p202610", "orders_p202611", "orders_p202612", "orders_p202701"), names(plan), plan.issues()::toString);
		assertEquals(LocalDate.of(2026, 10, 1), plan.creates().get(0).bound().lower().get(0).value());
	}

	@Test
	void stopsWhenMorePeriodsAreMissingThanKept() {
		PartitionPlan plan = plan(policy(1, null, null), months("2025-01-01"), null);
		assertTrue(plan.stopped());
		assertTrue(has(plan, Code.PERIODS_MISSING), plan.issues()::toString);
		assertTrue(plan.creates().isEmpty());
		// a retention keeps more periods
		PartitionPlan kept = plan(policy(1, 24, null), months("2025-01-01"), null);
		assertFalse(kept.stopped(), kept.issues()::toString);
		assertEquals(25, kept.creates().size());
	}

	@Test
	void stopsAtAHighestBoundInsideAPeriod() {
		PartitionPlan plan = plan(policy(1, null, null), months("2026-10-15"), null);
		assertTrue(plan.stopped());
		assertTrue(has(plan, Code.BOUND_NOT_ALIGNED), plan.issues()::toString);
	}

	@Test
	void splitsAnEmptyPartitionUpToMaxvalue() {
		PartitionPlan plan = plan(policy(1, null, null), months("2026-12-01", "MAXVALUE"), rows(0));
		assertFalse(plan.stopped(), plan.issues()::toString);
		assertEquals(List.of("orders_p202612", "orders_p202701"), names(plan), plan.issues()::toString);
		assertEquals("SPLIT pmax orders_p202612 < 2027-01-01", plan.creates().get(0).sql().get(0).getSqlText());
		assertTrue(plan.creates().get(0).isReady());
		assertNull(plan.creates().get(0).defaultRowMove());
		assertTrue(has(plan, Code.DEFAULT_PARTITION_PRESENT));
		// the partition up to MAXVALUE is not expired or held
		assertTrue(plan.expired().isEmpty());
	}

	@Test
	void aPartitionUpToMaxvalueThatIsNotCountedIsNotReady() {
		PartitionPlan plan = plan(policy(0, null, null), months("2026-12-01", "MAXVALUE"), null);
		assertEquals(1, plan.creates().size());
		assertFalse(plan.creates().get(0).isReady());
	}

	@Test
	void splitsAPartitionWithRowsOnlyWithMoveRows() {
		PartitionPlan refused = plan(policy(1, null, null), months("2026-12-01", "MAXVALUE"), rows(5));
		assertTrue(has(refused, Code.DEFAULT_PARTITION_HAS_ROWS), refused.issues()::toString);
		assertTrue(refused.creates().isEmpty());
		PartitionPlan over = plan(policy(1, null, DefaultRowMovePolicy.move(4)), months("2026-12-01", "MAXVALUE"),
				rows(5));
		assertTrue(has(over, Code.DEFAULT_ROWS_OVER_LIMIT), over.issues()::toString);
		assertTrue(over.creates().isEmpty());
		PartitionPlan moved = plan(policy(1, null, DefaultRowMovePolicy.move(5)), months("2026-12-01", "MAXVALUE"),
				rows(5));
		assertEquals(List.of("orders_p202612", "orders_p202701"), names(moved));
		DefaultRowMove move = moved.creates().get(0).defaultRowMove();
		assertNotNull(move);
		assertNull(move.sql());
		assertEquals(5, move.rows());
		assertEquals("pmax", move.name());
		assertTrue(moved.creates().get(0).isReady());
	}

	@Test
	void createsNothingAboveAPeriodThatIsNotCreated() {
		// the name of December is used by another table
		PartitionPlan plan = new PartitionPlanner().plan(policy(1, null, null), parent(),
				months("2026-11-01", "2026-12-01"), List.of("orders_p202612"), FACTORY,
				IdentifierLimit.characters(64), NOW);
		assertTrue(has(plan, Code.NAME_IN_USE), plan.issues()::toString);
		assertTrue(has(plan, Code.PERIODS_MISSING), plan.issues()::toString);
		assertTrue(plan.creates().isEmpty());
	}

	@Test
	void aConvertedKeyTakesIntervalsAtOrAboveItsUnit() {
		PartitionKey days = PartitionKey.converted("created", "date", LocalDate.class, "to_days(created)",
				PartitionInterval.DAY);
		assertTrue(days.accepts(PartitionInterval.DAY));
		assertTrue(days.accepts(PartitionInterval.MONTH));
		assertTrue(days.accepts(PartitionInterval.year(4)));
		assertFalse(days.accepts(PartitionInterval.HOUR));
		PartitionKey years = PartitionKey.converted("created", "date", LocalDate.class, "year(created)",
				PartitionInterval.YEAR);
		assertTrue(years.accepts(PartitionInterval.YEAR));
		assertFalse(years.accepts(PartitionInterval.year(4)));
		assertFalse(years.accepts(PartitionInterval.MONTH));
		assertFalse(days.isExpression());
		assertEquals("to_days(created)", days.describe());
	}

	@Test
	void detachesTheLowestPartitionThatHoldsEveryOlderValue() {
		PartitionDdlFactory detaching = new PartitionDdlFactory() {
			@Override
			public java.util.Set<PartitionOperation> supportedOperations() {
				return java.util.EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.DETACH);
			}

			@Override
			public boolean upperBoundsOnly() {
				return true;
			}

			@Override
			public boolean requiresNoTransaction(DetachMode mode) {
				return true;
			}

			@Override
			public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
				return List.of(new SqlOperation("ADD " + partition.getName()));
			}

			@Override
			public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
				return List.of(new SqlOperation("DETACH " + partition.getName()));
			}
		};
		PartitionPolicy policy = new PartitionPolicy("orders", "shop", "orders", PartitionInterval.MONTH, TOKYO, 1, 2,
				null, new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 2), null, null);
		PartitionPlan plan = new PartitionPlanner().plan(policy, parent(),
				months("2026-08-01", "2026-09-01", "2026-10-01", "2026-11-01", "2026-12-01", "2027-01-01"), List.of(),
				detaching, IdentifierLimit.characters(64), NOW, null);
		assertFalse(has(plan, Code.EXPIRED_NOT_AUTOMATIC), plan.issues()::toString);
		assertEquals(List.of("orders_p202607", "orders_p202608"),
				plan.detaches().stream().map(PlannedPartition::name).toList(), plan.issues()::toString);
		assertFalse(plan.detaches().get(0).transactional());
	}
}
