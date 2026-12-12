package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionDdlFactory.DetachMode;
import com.sqlapp.data.db.partition.PartitionOperation;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Table;

class PostgresPartitionDdlFactoryTest {

	private static Table parent(String type, String... columns) {
		Table table = new Table("events");
		table.setSchemaName("public");
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(type);
		for (String column : columns) {
			table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn(column));
		}
		return table;
	}

	private static Table partition(String name) {
		Table table = new Table(name);
		table.setSchemaName("public");
		return table;
	}

	private static PartitionDdlFactory factory(Dialect dialect) {
		return dialect.createPartitionDdlFactory();
	}

	private static String createSql(Dialect dialect, Table parent, String name, PartitionBound bound) {
		return factory(dialect).createPartition(parent, partition(name), bound).getFirst().getSqlText();
	}

	@Test
	void createsRangePartitionOfDates() {
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2024-01-01", LocalDate.of(2024, 1, 1))),
				List.of(PartitionBoundValue.of("2024-02-01", LocalDate.of(2024, 2, 1))), null);
		assertEquals(
				"CREATE TABLE public.events_2024_01 PARTITION OF public.events FOR VALUES FROM ('2024-01-01') TO ('2024-02-01')",
				createSql(DialectHolder.postgreSQL100, parent("RANGE", "created_on"), "events_2024_01", bound));
	}

	@Test
	void writesOffsetSoThatTheSessionTimeZoneDoesNotMatter() {
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("x", OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHours(9)))),
				List.of(PartitionBoundValue.of("x", OffsetDateTime.of(2024, 2, 1, 0, 0, 0, 0, ZoneOffset.UTC))), null);
		assertEquals(
				"CREATE TABLE public.e PARTITION OF public.events FOR VALUES FROM ('2024-01-01 00:00:00+09:00') TO ('2024-02-01 00:00:00+00:00')",
				createSql(DialectHolder.postgreSQL100, parent("RANGE", "created_at"), "e", bound));
	}

	@Test
	void writesFractionOnlyWhenPresent() {
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("x", LocalDateTime.of(2024, 1, 1, 0, 0, 0, 500_000_000))),
				List.of(PartitionBoundValue.of("x", LocalDateTime.of(2024, 1, 2, 0, 0))), null);
		assertEquals(
				"CREATE TABLE public.e PARTITION OF public.events FOR VALUES FROM ('2024-01-01 00:00:00.5') TO ('2024-01-02 00:00:00')",
				createSql(DialectHolder.postgreSQL100, parent("RANGE", "created_at"), "e", bound));
	}

	@Test
	void createsMultiColumnRangeWithMinValueAndQuotedNames() {
		Table parent = parent("RANGE", "tenant_id", "created_on");
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("1"), PartitionBoundValue.minValue()),
				List.of(PartitionBoundValue.of("1"), PartitionBoundValue.maxValue()), null);
		String sql = createSql(DialectHolder.postgreSQL100, parent, "Tenant 1", bound);
		assertTrue(sql.endsWith("FOR VALUES FROM ('1', MINVALUE) TO ('1', MAXVALUE)"), sql);
		assertTrue(sql.contains("public.\"Tenant 1\""), sql);
	}

	@Test
	void createsListPartitionWithEscapedValue() {
		PartitionBound bound = PartitionBound
				.list(List.of(List.of(PartitionBoundValue.of("it's")), List.of(PartitionBoundValue.nullValue())), null);
		assertTrue(createSql(DialectHolder.postgreSQL100, parent("LIST", "code"), "e", bound)
				.endsWith("FOR VALUES IN ('it''s', NULL)"));
	}

	@Test
	void createsHashAndDefaultFromPostgres11() {
		assertTrue(createSql(DialectHolder.postgreSQL110, parent("HASH", "id"), "e", PartitionBound.hash(4, 1, null))
				.endsWith("FOR VALUES WITH (MODULUS 4, REMAINDER 1)"));
		assertTrue(createSql(DialectHolder.postgreSQL110, parent("RANGE", "id"), "e", PartitionBound.defaultBound(null))
				.endsWith("PARTITION OF public.events DEFAULT"));
		assertThrows(IllegalArgumentException.class, () -> createSql(DialectHolder.postgreSQL100, parent("HASH", "id"),
				"e", PartitionBound.hash(4, 1, null)));
		assertThrows(IllegalArgumentException.class, () -> createSql(DialectHolder.postgreSQL100, parent("RANGE", "id"),
				"e", PartitionBound.defaultBound(null)));
		assertThrows(IllegalArgumentException.class, () -> createSql(DialectHolder.postgreSQL110, parent("HASH", "id"),
				"e", PartitionBound.defaultBound(null)));
	}

	@Test
	void rejectsBoundThatDoesNotFitTheParent() {
		PartitionBound range = PartitionBound.range(List.of(PartitionBoundValue.of("1")),
				List.of(PartitionBoundValue.of("2")), null);
		assertThrows(IllegalArgumentException.class,
				() -> createSql(DialectHolder.postgreSQL100, parent("LIST", "id"), "e", range));
		assertThrows(IllegalArgumentException.class,
				() -> createSql(DialectHolder.postgreSQL100, parent("RANGE", "a", "b"), "e", range));
		assertThrows(IllegalArgumentException.class,
				() -> createSql(DialectHolder.postgreSQL100, new Table("plain"), "e", range));
		assertThrows(IllegalArgumentException.class, () -> createSql(DialectHolder.postgreSQL100, parent("RANGE", "id"),
				"e", PartitionBound.unknown("FOR VALUES FROM ('a'::text) TO ('b')")));
	}

	@Test
	void detachesPartition() {
		PartitionDdlFactory factory = factory(DialectHolder.postgreSQL100);
		assertEquals("ALTER TABLE public.events DETACH PARTITION public.e", factory
				.detachPartition(parent("RANGE", "id"), partition("e"), DetachMode.NORMAL).getFirst().getSqlText());
		assertFalse(factory.requiresNoTransaction(DetachMode.NORMAL));
	}

	@Test
	void detachesConcurrentlyFromPostgres14() {
		assertThrows(IllegalArgumentException.class, () -> factory(DialectHolder.postgreSQL130)
				.detachPartition(parent("RANGE", "id"), partition("e"), DetachMode.CONCURRENTLY));
		PartitionDdlFactory factory = factory(DialectHolder.postgreSQL140);
		assertEquals("ALTER TABLE public.events DETACH PARTITION public.e CONCURRENTLY",
				factory.detachPartition(parent("RANGE", "id"), partition("e"), DetachMode.CONCURRENTLY).getFirst()
						.getSqlText());
		assertTrue(factory.requiresNoTransaction(DetachMode.CONCURRENTLY));
	}

	@Test
	void finishesPendingDetachesFromPostgres14() {
		assertThrows(IllegalArgumentException.class, () -> factory(DialectHolder.postgreSQL130)
				.detachPartition(parent("RANGE", "id"), partition("e"), DetachMode.FINALIZE));
		PartitionDdlFactory factory = factory(DialectHolder.postgreSQL140);
		assertEquals("ALTER TABLE public.events DETACH PARTITION public.e FINALIZE", factory
				.detachPartition(parent("RANGE", "id"), partition("e"), DetachMode.FINALIZE).getFirst().getSqlText());
		assertTrue(factory.requiresNoTransaction(DetachMode.FINALIZE));
	}

	@Test
	void reportsSupportedOperationsByVersion() {
		assertFalse(
				factory(DialectHolder.postgreSQL100).supportedOperations().contains(PartitionOperation.CREATE_HASH));
		assertTrue(
				factory(DialectHolder.postgreSQL110).supportedOperations().contains(PartitionOperation.CREATE_DEFAULT));
		assertFalse(factory(DialectHolder.postgreSQL130).supportedOperations()
				.contains(PartitionOperation.DETACH_CONCURRENTLY));
		assertTrue(factory(DialectHolder.postgreSQL180).supportedOperations()
				.contains(PartitionOperation.DETACH_CONCURRENTLY));
		assertEquals(null, DialectHolder.postgreSQL96.createPartitionDdlFactory());
	}
}
