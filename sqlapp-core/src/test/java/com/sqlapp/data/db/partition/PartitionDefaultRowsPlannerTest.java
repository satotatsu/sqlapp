package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Severity;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Table;

/**
 * Planning with rows of new partitions in the default partition. See
 * {@code docs/development/partition-default-rows.md}.
 */
class PartitionDefaultRowsPlannerTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	/** 2026-12-05 10:00 in Tokyo: December and January are planned. */
	private static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");
	private static final IdentifierLimit PG = IdentifierLimit.bytes(63, StandardCharsets.UTF_8);
	private static final ExistingPartition DEFAULT = new ExistingPartition("public", "events_default",
			PartitionBound.defaultBound("DEFAULT"));

	private static Table parent() {
		Table table = new Table("events");
		table.setSchemaName("public");
		table.getColumns().add(new Column("created").setDataType(DataType.DATE));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType("RANGE");
		table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created"));
		return table;
	}

	private static PartitionPolicy policy(DefaultRowMovePolicy defaultPartition) {
		return new PartitionPolicy("events-monthly", null, "events", PartitionInterval.MONTH, TOKYO, 1, null, null,
				null, defaultPartition);
	}

	private static SqlOperation sql(String text) {
		return new SqlOperation(text, SqlType.ALTER);
	}

	private static PartitionDdlFactory factory(boolean moves) {
		return new PartitionDdlFactory() {
			@Override
			public Set<PartitionOperation> supportedOperations() {
				return moves ? EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS)
						: EnumSet.of(PartitionOperation.CREATE_RANGE);
			}

			@Override
			public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
				return List.of(sql("CREATE " + partition.getName()));
			}

			@Override
			public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
				return List.of();
			}

			@Override
			public DefaultRowMove.Sql moveDefaultRows(Table parent, Table partition, PartitionBound bound,
					Table defaultPartition, PartitionKey key, List<String> columns) {
				String name = partition.getName();
				return new DefaultRowMove.Sql(sql("LOCK " + defaultPartition.getName()), sql("LIKE " + name),
						sql("CHECK " + name), sql("MOVE " + key.columnName() + " " + columns), sql("ATTACH " + name),
						sql("UNCHECK " + name));
			}
		};
	}

	/** A reader with fixed counts and facts; it records the limit of each count. */
	private static final class Reader implements DefaultPartitionRows.Reader {
		final List<Long> counts;
		DefaultPartitionRows.Facts facts = new DefaultPartitionRows.Facts(42, true, List.of(), List.of(), List.of(),
				List.of(), List.of("id", "created"), false);
		final List<Long> limits = new ArrayList<>();
		int factReads;

		Reader(Long... counts) {
			this.counts = List.of(counts);
		}

		@Override
		public DefaultPartitionRows.Facts facts(Table parent, ExistingPartition defaultPartition) {
			factReads++;
			return facts;
		}

		@Override
		public List<Long> count(Table parent, ExistingPartition defaultPartition, PartitionKey key,
				List<PartitionBound> bounds, long limit) {
			assertEquals("created", key.columnName());
			assertEquals(counts.size(), bounds.size());
			limits.add(limit);
			return counts;
		}
	}

	private static PartitionPlan plan(PartitionPolicy policy, PartitionDdlFactory factory, Reader reader) {
		return new PartitionPlanner().plan(policy, parent(), List.of(DEFAULT), List.of(), factory, PG, NOW, reader);
	}

	private static boolean has(PartitionPlan plan, Code code) {
		return plan.issues().stream().anyMatch(i -> i.code() == code);
	}

	@Test
	void plansAsBeforeWithoutRowsAndReadsNoFacts() {
		Reader reader = new Reader(0L, 0L);
		PartitionPlan plan = plan(policy(null), factory(true), reader);
		assertEquals(2, plan.creates().size());
		assertNull(plan.creates().get(0).defaultRowMove());
		assertFalse(plan.hasErrors());
		assertTrue(has(plan, Code.DEFAULT_PARTITION_PRESENT));
		// without moveRows only whether a row exists is read
		assertEquals(List.of(1L), reader.limits);
		assertEquals(0, reader.factReads);
	}

	@Test
	void reportsRowsThatThePolicyDoesNotMove() {
		PartitionPlan plan = plan(policy(null), factory(true), new Reader(1L, 0L));
		assertTrue(has(plan, Code.DEFAULT_PARTITION_HAS_ROWS));
		assertTrue(plan.hasErrors());
		assertEquals(List.of("events_p202701"), plan.creates().stream().map(PlannedPartition::name).toList());
	}

	@Test
	void plansTheMoveOfTheRows() {
		Reader reader = new Reader(3L, 0L);
		PartitionPlan plan = plan(policy(DefaultRowMovePolicy.move(10)), factory(true), reader);
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals(List.of(11L), reader.limits);
		PlannedPartition december = plan.creates().get(0);
		DefaultRowMove move = december.defaultRowMove();
		assertEquals(3, move.rows());
		assertEquals(10, move.maxRows());
		assertEquals(42, move.id());
		assertEquals("public.events_default", move.qualifiedName());
		assertEquals(List.of("LOCK events_default", "LIKE events_p202612", "CHECK events_p202612",
				"MOVE created [id, created]", "ATTACH events_p202612", "UNCHECK events_p202612"),
				december.sql().stream().map(SqlOperation::getSqlText).toList());
		assertTrue(december.isReady());
		assertTrue(december.preconditions().stream()
				.noneMatch(p -> p.description().startsWith("The default partition has no rows")));
		assertEquals(PartitionApprovedPlan.Operation.CREATE_PARTITION_MOVING_DEFAULT_ROWS,
				PartitionApprovedPlan.creates(plan).get(0).operation());
		assertEquals(PartitionApprovedPlan.Operation.CREATE_PARTITION,
				PartitionApprovedPlan.creates(plan).get(1).operation());
		// the second partition has no rows and is created as before
		assertNull(plan.creates().get(1).defaultRowMove());
	}

	@Test
	void stopsAPartitionOverTheLimit() {
		PartitionPlan plan = plan(policy(DefaultRowMovePolicy.move(2)), factory(true), new Reader(3L, 0L));
		assertTrue(has(plan, Code.DEFAULT_ROWS_OVER_LIMIT));
		assertEquals(1, plan.creates().size());
	}

	@Test
	void stopsWhenRowsCannotBeMovedSafely() {
		Reader reader = new Reader(3L, 0L);
		reader.facts = new DefaultPartitionRows.Facts(42, true, List.of("public.orders.orders_event_fk"),
				List.of("public.events_default.audit"), List.of(), List.of(), List.of("id", "created"), false);
		PartitionPlan plan = plan(policy(DefaultRowMovePolicy.move(10)), factory(true), reader);
		assertEquals(2, plan.issues().stream().filter(i -> i.code() == Code.DEFAULT_ROWS_NOT_MOVABLE).count());
		assertEquals(1, plan.creates().size());
		assertNull(plan.creates().get(0).defaultRowMove());
	}

	@Test
	void stopsAPublishedDefaultPartitionWithoutReplicaIdentity() {
		Reader reader = new Reader(3L, 0L);
		reader.facts = new DefaultPartitionRows.Facts(42, true, List.of(), List.of(), List.of(), List.of("pub"),
				List.of("id", "created"), true);
		PartitionPlan plan = plan(policy(DefaultRowMovePolicy.move(10)), factory(true), reader);
		assertTrue(has(plan, Code.DEFAULT_ROWS_NOT_MOVABLE));
	}

	@Test
	void warnsWhenTheTableIsPublished() {
		Reader reader = new Reader(3L, 0L);
		reader.facts = new DefaultPartitionRows.Facts(42, true, List.of(), List.of(), List.of(), List.of("pub"),
				List.of("id", "created"), false);
		PartitionPlan plan = plan(policy(DefaultRowMovePolicy.move(10)), factory(true), reader);
		assertFalse(plan.hasErrors());
		PartitionPlanIssue issue = plan.issues().stream().filter(i -> i.code() == Code.DEFAULT_PARTITION_PUBLISHED)
				.findFirst().orElseThrow();
		assertEquals(Severity.WARNING, issue.severity());
		assertTrue(plan.creates().get(0).defaultRowMove() != null);
	}

	@Test
	void reportsADialectThatCannotMoveRows() {
		PartitionPlan plan = plan(policy(DefaultRowMovePolicy.move(10)), factory(false), new Reader(3L, 0L));
		assertTrue(has(plan, Code.UNSUPPORTED_OPERATION));
		assertEquals(1, plan.creates().size());
	}

	@Test
	void keepsTheMoveInThePolicyFingerprintAndThePlan() {
		Reader none = new Reader(0L, 0L);
		Reader some = new Reader(3L, 0L);
		PartitionPolicy policy = policy(DefaultRowMovePolicy.move(10));
		assertFalse(PartitionMaintenance.policyFingerprint(policy)
				.equals(PartitionMaintenance.policyFingerprint(policy(null))));
		assertTrue(plan(policy, factory(true), none).creates().get(0).defaultRowMove() == null);
		assertTrue(plan(policy, factory(true), some).creates().get(0).defaultRowMove() != null);
	}

	@Test
	void validatesThePolicy() {
		assertThrows(IllegalArgumentException.class, () -> new DefaultRowMovePolicy(true, null));
		assertThrows(IllegalArgumentException.class, () -> new DefaultRowMovePolicy(false, 10L));
		assertThrows(IllegalArgumentException.class, () -> new DefaultRowMovePolicy(true, 0L));
		assertTrue(policy(DefaultRowMovePolicy.move(1)).movesDefaultRows());
		assertFalse(policy(null).movesDefaultRows());
	}
}
