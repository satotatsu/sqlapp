/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Partition changes that no SQL is generated for.
 */
class PostgresPartitionChangesTest {

	private static final Dialect DIALECT = DialectHolder.postgreSQL110;

	@Test
	void stopsWithEveryChangedBound() {
		Schema original = schema();
		Schema target = schema();
		target.getTables().get("events_2024_01").getPartitionParent().setHighValue("'2024-03-01 00:00:00+09'");
		target.getTables().get("regions_jp").getPartitionParent().setHighValue("'JP', 'KR'");
		setBound(target.getTables().get("regions_other"), "FOR VALUES IN ('CN')");
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> sql(original, target));
		String message = e.getMessage();
		assertTrue(message.contains("skipPartitionChanges"), message);
		assertTrue(message.contains("\n  partition public.events_2024_01 of public.events:"
				+ " FOR VALUES FROM ('2024-01-01 00:00:00+09') TO ('2024-02-01 00:00:00+09')"
				+ " -> FOR VALUES FROM ('2024-01-01 00:00:00+09') TO ('2024-03-01 00:00:00+09')"), message);
		assertTrue(message.contains("\n  partition public.regions_jp of public.regions:"
				+ " FOR VALUES IN ('JP') -> FOR VALUES IN ('JP', 'KR')"), message);
		assertTrue(
				message.contains(
						"\n  partition public.regions_other of public.regions:" + " DEFAULT -> FOR VALUES IN ('CN')"),
				message);
		assertEquals(3, message.lines().filter(line -> line.startsWith("  partition ")).count(), message);
	}

	@Test
	void collectsChangesOfEverySchema() {
		Catalog original = new Catalog("db");
		Catalog target = new Catalog("db");
		original.getSchemas().add(schema());
		target.getSchemas().add(schema());
		Schema other = schema();
		other.setName("other");
		original.getSchemas().add(other);
		Schema otherTarget = schema();
		otherTarget.setName("other");
		target.getSchemas().add(otherTarget);
		target.getSchemas().get("public").getTables().get("regions_jp").getPartitionParent().setHighValue("'KR'");
		otherTarget.getTables().get("regions_jp").getPartitionParent().setHighValue("'KR'");
		original.setDialect(DIALECT);
		target.setDialect(DIALECT);
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> DIALECT.createSqlFactoryRegistry().createSql(original.diff(target)));
		assertTrue(e.getMessage().contains("partition public.regions_jp of public.regions"), e.getMessage());
		assertTrue(e.getMessage().contains("partition other.regions_jp of other.regions"), e.getMessage());
	}

	@Test
	void keepsBoundsOfTheSameMeaning() {
		Schema original = schema();
		Schema target = schema();
		// the same instants read in another time zone
		target.getTables().get("events_2024_01").getPartitionParent().setLowValue("'2023-12-31 15:00:00+00'");
		target.getTables().get("events_2024_01").getPartitionParent().setHighValue("'2024-01-31 15:00:00+00'");
		// LIST values are a set
		target.getTables().get("regions_jkr").getPartitionParent().setHighValue("'KR',   'JP'");
		// an older XML with the expression in the bound specifics, in another case
		setBound(target.getTables().get("regions_other"), " default ");
		assertTrue(PostgresPartitionChanges.find(original, target).isEmpty(),
				() -> PostgresPartitionChanges.find(original, target).toString());
		assertTrue(sql(original, target).isEmpty());
	}

	@Test
	void comparesUnreadableBoundsAsText() {
		Schema original = schema();
		Schema target = schema();
		// the parent is not known, so the types are not known
		original.getTables().remove("events");
		target.getTables().remove("events");
		target.getTables().get("events_2024_01").getPartitionParent().setLowValue("'2023-12-31 15:00:00+00'");
		assertEquals(1, PostgresPartitionChanges.find(original, target).size());
		target.getTables().get("events_2024_01").getPartitionParent().setLowValue("'2024-01-01 00:00:00+09'");
		assertTrue(PostgresPartitionChanges.find(original, target).isEmpty());
		// a bound that cannot be parsed is the same only as the same text
		setBound(original.getTables().get("regions_other"), "FOR VALUES IN ('X'::text)");
		setBound(target.getTables().get("regions_other"), "for values in ( 'X'::text )");
		assertTrue(PostgresPartitionChanges.find(original, target).isEmpty());
		setBound(target.getTables().get("regions_other"), "FOR VALUES IN ('x'::text)");
		assertEquals(1, PostgresPartitionChanges.find(original, target).size());
	}

	@Test
	void reportsChangedParentsAndDefaultBounds() {
		Schema original = schema();
		Schema target = schema();
		// DEFAULT -> a bound, and a bound -> DEFAULT
		setBound(original.getTables().get("regions_jp"), "DEFAULT");
		setBound(target.getTables().get("regions_other"), null);
		target.getTables().get("regions_other").getPartitionParent().setHighValue("'CN'");
		// another parent, and no longer a partition
		target.getTables().get("events_2024_01").setPartitionParent(new Table("regions").setSchemaName("public"), null,
				"'US'");
		target.getTables().get("regions_jkr").setPartitionParent(null);
		List<String> changes = PostgresPartitionChanges.find(original, target).stream().map(Object::toString)
				.collect(Collectors.toList());
		assertEquals(List.of(
				"partition public.events_2024_01 of public.events -> public.regions:"
						+ " FOR VALUES FROM ('2024-01-01 00:00:00+09') TO ('2024-02-01 00:00:00+09')"
						+ " -> FOR VALUES IN ('US')",
				"partition public.regions_jp of public.regions: DEFAULT -> FOR VALUES IN ('JP')",
				"partition public.regions_jkr of public.regions -> (none): FOR VALUES IN ('JP', 'KR')"
						+ " -> (not a partition)",
				"partition public.regions_other of public.regions: DEFAULT -> FOR VALUES IN ('CN')"), changes);
	}

	@Test
	void reportsChangedPartitionKeys() {
		Schema original = schema();
		Schema target = schema();
		target.getTables().get("regions").getSpecifics().put("postgres.partitionBy", "LIST (lower(region))");
		assertEquals(
				List.of("partitioned table public.regions: PARTITION BY LIST (region)"
						+ " -> PARTITION BY LIST (lower(region))"),
				PostgresPartitionChanges.find(original, target).stream().map(Object::toString).toList());
		target.getTables().get("regions").getSpecifics().put("postgres.partitionBy", " list ( REGION ) ");
		assertTrue(PostgresPartitionChanges.find(original, target).isEmpty());
		target.getTables().get("regions").setPartitioning(null);
		target.getTables().get("regions").getSpecifics().remove("postgres.partitionBy");
		assertThrows(IllegalArgumentException.class, () -> sql(original, target));
	}

	@Test
	void leavesPartitionsOutByDefault() {
		Schema original = schema();
		// partitions the maintenance added and detached, and a changed bound
		Table added = original.getTables().get("events_2024_01").clone();
		added.setName("events_2099_01");
		added.getPartitionParent().setLowValue("'2099-01-01 00:00:00+09'");
		added.getPartitionParent().setHighValue("'2099-02-01 00:00:00+09'");
		original.getTables().add(added);
		Schema target = schema();
		target.getTables().remove(target.getTables().get("regions_other"));
		target.getTables().get("regions_jp").getPartitionParent().setHighValue("'JP', 'KR'");
		target.getTables().get("events").getColumns().add("memo", c -> c.setDataType(DataType.VARCHAR).setLength(20));
		List<String> texts = DIALECT.createSqlFactoryRegistry()
				.createSql(original.diff(target, new DefaultSchemaEqualsHandler())).stream()
				.map(o -> o.getSqlType() + ": " + o.getSqlText()).toList();
		assertEquals(1, texts.size(), texts::toString);
		assertTrue(texts.get(0).startsWith("ALTER: ALTER TABLE public.events ADD COLUMN memo VARCHAR(20)"),
				texts::toString);
		// a partition key change is still stopped
		Schema keyChanged = schema();
		keyChanged.getTables().get("regions").getSpecifics().put("postgres.partitionBy", "LIST (lower(region))");
		assertThrows(IllegalArgumentException.class, () -> DIALECT.createSqlFactoryRegistry()
				.createSql(schema().diff(keyChanged, new DefaultSchemaEqualsHandler())));
		assertFalse(DefaultSchemaEqualsHandler.DEFAULT_INSTANCE.isComparePartitions());
	}

	@Test
	void comparesPartitionsWhenAsked() {
		Schema original = schema();
		Schema target = schema();
		target.getTables().remove(target.getTables().get("regions_other"));
		List<String> texts = DIALECT.createSqlFactoryRegistry()
				.createSql(original.diff(target, new DefaultSchemaEqualsHandler().setComparePartitions(true))).stream()
				.map(SqlOperation::getSqlText).toList();
		assertEquals(List.of("DROP TABLE IF EXISTS public.regions_other"), texts);
	}

	@Test
	void createsANewPartitionedTableWithItsPartitions() {
		Schema original = new Schema("public");
		original.setDialect(DIALECT);
		Schema target = schema();
		List<String> texts = DIALECT.createSqlFactoryRegistry()
				.createSql(original.diff(target, new DefaultSchemaEqualsHandler())).stream()
				.map(SqlOperation::getSqlText).toList();
		assertTrue(texts.stream().anyMatch(t -> t.startsWith("CREATE TABLE public.events_2024_01 PARTITION OF")),
				texts::toString);
	}

	@Test
	void skipsChangesWithWarnings() {
		Schema original = schema();
		Schema target = schema();
		target.getTables().get("regions_jp").getPartitionParent().setHighValue("'JP', 'KR'");
		target.getTables().get("regions").getSpecifics().put("postgres.partitionBy", "LIST (lower(region))");
		target.getTables().get("events").getColumns().add("memo", c -> c.setDataType(DataType.VARCHAR).setLength(20));
		List<SqlOperation> operations = DIALECT.createSqlFactoryRegistry()
				.createSql(original.diff(target,
						new DefaultSchemaEqualsHandler().setComparePartitions(true).setSkipPartitionChanges(true)));
		List<String> texts = operations.stream().map(o -> o.getSqlType() + ": " + o.getSqlText()).toList();
		assertEquals(List.of(
				"COMMENT: -- WARNING: not applied, partitioned table public.regions: PARTITION BY LIST (region)"
						+ " -> PARTITION BY LIST (lower(region))",
				"COMMENT: -- WARNING: not applied, partition public.regions_jp of public.regions:"
						+ " FOR VALUES IN ('JP') -> FOR VALUES IN ('JP', 'KR')"),
				texts.subList(0, 2));
		assertEquals(3, texts.size(), texts::toString);
		assertTrue(texts.get(2).startsWith("ALTER: ALTER TABLE public.events ADD COLUMN memo VARCHAR(20)"),
				texts::toString);
		// the shared instance is not changed
		assertFalse(DefaultSchemaEqualsHandler.DEFAULT_INSTANCE.isSkipPartitionChanges());
	}

	@Test
	void stopsAtATableDifference() {
		Schema original = schema();
		Schema target = schema();
		target.getTables().get("events_2024_01").getPartitionParent().setLowValue("'2023-12-31 15:00:00+00'");
		// the same instant: the parent in the schema gives the key type
		assertTrue(DIALECT.createSqlFactoryRegistry()
				.createSql(original.getTables().get("events_2024_01").diff(target.getTables().get("events_2024_01")))
				.isEmpty());
		target.getTables().get("events_2024_01").getPartitionParent().setLowValue("'2024-01-02 00:00:00+09'");
		assertThrows(IllegalArgumentException.class, () -> DIALECT.createSqlFactoryRegistry()
				.createSql(original.getTables().get("events_2024_01").diff(target.getTables().get("events_2024_01"))));
	}

	@Test
	void createsAndDropsPartitions() {
		Schema original = schema();
		Schema target = schema();
		target.getTables().remove("regions_jkr");
		Table added = partition("events_2024_02", "events", "'2024-02-01 00:00:00+09'", "'2024-03-01 00:00:00+09'");
		target.getTables().add(added);
		List<String> texts = sql(original, target).stream().map(o -> o.getSqlType() + ": " + o.getSqlText()).toList();
		assertTrue(texts.stream().anyMatch(t -> t.startsWith("DROP: DROP TABLE") && t.contains("regions_jkr")),
				texts::toString);
		assertTrue(texts.stream().anyMatch(t -> t.startsWith(
				"CREATE: CREATE TABLE public.events_2024_02 PARTITION OF public.events\nFOR VALUES FROM ('2024-02-01 00:00:00+09') TO ('2024-03-01 00:00:00+09')")),
				texts::toString);
		assertFalse(texts.stream().anyMatch(t -> t.startsWith("COMMENT:")), texts::toString);
	}

	private static List<SqlOperation> sql(Schema original, Schema target) {
		return DIALECT.createSqlFactoryRegistry().createSql(original.diff(target)).stream()
				.map(operation -> new SqlOperation(operation.getSqlText().replace("\r", ""), operation.getSqlType()))
				.toList();
	}

	private static void setBound(Table table, String bound) {
		if (bound == null) {
			table.getSpecifics().remove(Postgres100TableReader.PARTITION_BOUND_SPECIFIC);
		} else {
			table.getSpecifics().put(Postgres100TableReader.PARTITION_BOUND_SPECIFIC, bound);
		}
	}

	/**
	 * events: RANGE (created_at timestamptz), regions: LIST (region).
	 */
	private static Schema schema() {
		Schema schema = new Schema("public");
		schema.setDialect(DIALECT);
		Table events = table("events");
		events.toPartitioning();
		events.getPartitioning().setPartitioningType(PartitioningType.Range);
		events.getPartitioning().getPartitioningColumns().add("created_at");
		events.getSpecifics().put("postgres.partitionBy", "RANGE (created_at)");
		schema.getTables().add(events);
		schema.getTables()
				.add(partition("events_2024_01", "events", "'2024-01-01 00:00:00+09'", "'2024-02-01 00:00:00+09'"));
		Table regions = table("regions");
		regions.toPartitioning();
		regions.getPartitioning().setPartitioningType(PartitioningType.List);
		regions.getPartitioning().getPartitioningColumns().add("region");
		regions.getSpecifics().put("postgres.partitionBy", "LIST (region)");
		schema.getTables().add(regions);
		schema.getTables().add(partition("regions_jp", "regions", null, "'JP'"));
		schema.getTables().add(partition("regions_jkr", "regions", null, "'JP', 'KR'"));
		Table other = partition("regions_other", "regions", null, null);
		setBound(other, "DEFAULT");
		schema.getTables().add(other);
		return schema;
	}

	private static Table table(String name) {
		Table table = new Table(name);
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("created_at", c -> c.setDataType(DataType.TIMESTAMP_WITH_TIMEZONE).setNotNull(true));
		table.getColumns().add("region", c -> c.setDataType(DataType.VARCHAR).setLength(2).setNotNull(true));
		return table;
	}

	private static Table partition(String name, String parent, String low, String high) {
		Table table = table(name);
		table.getColumns().forEach(c -> c.getSpecifics().put(Postgres100TableReader.INHERITED_SPECIFIC, "true"));
		table.setPartitionParent(new Table(parent).setSchemaName("public"), low, high);
		return table;
	}
}
