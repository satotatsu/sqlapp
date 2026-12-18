package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.partition.DefaultRowMove;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionDdlFactory.DetachMode;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;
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

	private static PartitionBound december() {
		return PartitionBound.range(List.of(PartitionBoundValue.of("2026-12-01", LocalDate.of(2026, 12, 1))),
				List.of(PartitionBoundValue.of("2027-01-01", LocalDate.of(2027, 1, 1))), null);
	}

	@Test
	void movesDefaultRowsFromPostgreSql11() {
		assertFalse(factory(DialectHolder.postgreSQL100).supportedOperations()
				.contains(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS));
		assertTrue(factory(DialectHolder.postgreSQL110).supportedOperations()
				.contains(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS));
		assertThrows(IllegalArgumentException.class,
				() -> factory(DialectHolder.postgreSQL100).moveDefaultRows(parent("RANGE", "created"),
						partition("events_p202612"), december(), partition("events_default"), CREATED,
						List.of("id", "created")));
	}

	@Test
	void writesTheStepsOfTheMoveOfDefaultRows() {
		DefaultRowMove.Sql sql = factory(DialectHolder.postgreSQL180).moveDefaultRows(parent("RANGE", "created"),
				partition("events_p202612"), december(), partition("events_default"), CREATED,
				List.of("id", "created", "note"));
		assertEquals(List.of("LOCK TABLE public.events_default IN SHARE ROW EXCLUSIVE MODE",
				"CREATE TABLE public.events_p202612 (LIKE public.events INCLUDING DEFAULTS INCLUDING CONSTRAINTS"
						+ " INCLUDING GENERATED INCLUDING STORAGE INCLUDING COMMENTS)",
				"ALTER TABLE public.events_p202612 ADD CONSTRAINT sqlapp_default_rows_bound CHECK (created IS NOT NULL"
						+ " AND created >= '2026-12-01' AND created < '2027-01-01')",
				"WITH moved AS (DELETE FROM public.events_default WHERE created >= '2026-12-01' AND created < '2027-01-01'"
						+ " RETURNING id, created, note) INSERT INTO public.events_p202612 (id, created, note)"
						+ " OVERRIDING SYSTEM VALUE SELECT id, created, note FROM moved",
				"ALTER TABLE public.events ATTACH PARTITION public.events_p202612 FOR VALUES FROM ('2026-12-01') TO ('2027-01-01')",
				"ALTER TABLE public.events_p202612 DROP CONSTRAINT sqlapp_default_rows_bound"),
				sql.list().stream().map(o -> o.getSqlText()).toList());
	}

	@Test
	void leavesOutIncludingGeneratedBeforePostgreSql12() {
		DefaultRowMove.Sql sql = factory(DialectHolder.postgreSQL110).moveDefaultRows(parent("RANGE", "created"),
				partition("events_p202612"), december(), partition("events_default"), CREATED, List.of("created"));
		assertFalse(sql.create().getSqlText().contains("GENERATED"), sql.create().getSqlText());
	}

	@Test
	void countsTheRowsOfEachRangeInOneQuery() {
		PartitionBound january = PartitionBound.range(List.of(PartitionBoundValue.of("x", LocalDate.of(2027, 1, 1))),
				List.of(PartitionBoundValue.of("x", LocalDate.of(2027, 2, 1))), null);
		assertEquals("SELECT (SELECT count(*) FROM (SELECT 1 FROM public.events_default WHERE created >= '2026-12-01'"
				+ " AND created < '2027-01-01' LIMIT 11) s1), (SELECT count(*) FROM (SELECT 1 FROM public.events_default"
				+ " WHERE created >= '2027-01-01' AND created < '2027-02-01' LIMIT 11) s2)",
				factory(DialectHolder.postgreSQL110).countRows(partition("events_default"), CREATED,
						List.of(december(), january), 11));
	}

	private static final PartitionKey CREATED = PartitionKey.column("created", LocalDate.class);

	private static PartitionKey expression(Class<?> valueClass, String zone) {
		return new PartitionKey(PartitionKey.Kind.EXPRESSION, "created", null, valueClass, "date_trunc",
				PartitionInterval.MONTH, zone == null ? null : ZoneId.of(zone), "timestamp_ops");
	}

	private static PartitionBound localDecember() {
		return PartitionBound.range(List.of(PartitionBoundValue.of("x", LocalDateTime.of(2026, 12, 1, 0, 0))),
				List.of(PartitionBoundValue.of("x", LocalDateTime.of(2027, 1, 1, 0, 0))), null);
	}

	@Test
	void writesTheKeyExpressionQualifiedByPgCatalog() {
		PostgresPartitionDdlFactory factory = (PostgresPartitionDdlFactory) factory(DialectHolder.postgreSQL110);
		assertEquals("pg_catalog.date_trunc('month'::pg_catalog.text, created)",
				factory.keyExpression(expression(LocalDateTime.class, null)));
		assertEquals(
				"pg_catalog.date_trunc('month'::pg_catalog.text, pg_catalog.timezone('Asia/Tokyo'::pg_catalog.text, created))",
				factory.keyExpression(expression(LocalDateTime.class, "Asia/Tokyo")));
		assertEquals("pg_catalog.date_trunc('month'::pg_catalog.text, created, 'Asia/Tokyo'::pg_catalog.text)",
				factory.keyExpression(expression(OffsetDateTime.class, "Asia/Tokyo")));
		assertEquals("created", factory.keyExpression(CREATED));
	}

	@Test
	void countsAndMovesRowsByTheKeyExpressionWithTypedBounds() {
		PartitionKey key = expression(LocalDateTime.class, null);
		String range = "pg_catalog.date_trunc('month'::pg_catalog.text, created) >= '2026-12-01 00:00:00'::pg_catalog.timestamp"
				+ " AND pg_catalog.date_trunc('month'::pg_catalog.text, created) < '2027-01-01 00:00:00'::pg_catalog.timestamp";
		assertEquals(
				"SELECT (SELECT count(*) FROM (SELECT 1 FROM public.events_default WHERE " + range + " LIMIT 11) s1)",
				factory(DialectHolder.postgreSQL110).countRows(partition("events_default"), key,
						List.of(localDecember()), 11));
		DefaultRowMove.Sql sql = factory(DialectHolder.postgreSQL180).moveDefaultRows(parent("RANGE", "created"),
				partition("events_p202612"), localDecember(), partition("events_default"), key,
				List.of("id", "created"));
		assertEquals(
				"ALTER TABLE public.events_p202612 ADD CONSTRAINT sqlapp_default_rows_bound CHECK (created IS NOT NULL"
						+ " AND " + range + ")",
				sql.addCheck().getSqlText());
		assertTrue(sql.move().getSqlText().contains("WHERE " + range + " RETURNING"), sql.move().getSqlText());
	}

	@Test
	void comparesTheZonedKeyWithInstants() {
		PartitionKey key = expression(OffsetDateTime.class, "Asia/Tokyo");
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("x", OffsetDateTime.of(2026, 11, 30, 15, 0, 0, 0, ZoneOffset.UTC))),
				List.of(PartitionBoundValue.of("x", OffsetDateTime.of(2026, 12, 31, 15, 0, 0, 0, ZoneOffset.UTC))),
				null);
		assertEquals(
				"SELECT (SELECT count(*) FROM (SELECT 1 FROM public.events_default WHERE"
						+ " pg_catalog.date_trunc('month'::pg_catalog.text, created, 'Asia/Tokyo'::pg_catalog.text)"
						+ " >= '2026-11-30 15:00:00+00:00'::pg_catalog.timestamptz AND"
						+ " pg_catalog.date_trunc('month'::pg_catalog.text, created, 'Asia/Tokyo'::pg_catalog.text)"
						+ " < '2026-12-31 15:00:00+00:00'::pg_catalog.timestamptz LIMIT 1) s1)",
				factory(DialectHolder.postgreSQL160).countRows(partition("events_default"), key, List.of(bound), 1));
	}
}
