/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Table;

/**
 * Partitions created with {@code PARTITION OF}.
 */
class Postgres100PartitionOfTest {

	private static final String INHERITED = Postgres100TableReader.INHERITED_SPECIFIC;

	@Test
	void leavesOutInheritedObjects() {
		Table table = partition(DialectHolder.postgreSQL110);
		assertEquals("""
				CREATE: CREATE TABLE public.events_2024 PARTITION OF public.events
				(
					  CONSTRAINT events_2024_local_check CHECK ((id > 0) )
				)
				FOR VALUES FROM ('2024-01-01') TO ('2025-01-01')
				---
				CREATE: CREATE INDEX IF NOT EXISTS events_2024_local_idx ON public.events_2024 ( created_at )""",
				text(create(DialectHolder.postgreSQL110, table)));
	}

	@Test
	void writesStorageOptionsAndTablespace() {
		Table table = partition(DialectHolder.postgreSQL110);
		table.getConstraints().remove("events_2024_local_check");
		table.getIndexes().remove("events_2024_local_idx");
		table.getSpecifics().put("fillfactor", "70");
		table.setTableSpaceName("fast space");
		assertEquals("""
				CREATE: CREATE TABLE public.events_2024 PARTITION OF public.events
				FOR VALUES FROM ('2024-01-01') TO ('2025-01-01')
				WITH (
					FILLFACTOR = 70
				)
				TABLESPACE "fast space\"""", text(create(DialectHolder.postgreSQL110, table)));
	}

	@Test
	void writesColumnOptions() {
		Table table = partition(DialectHolder.postgreSQL110);
		table.getConstraints().remove("events_2024_local_check");
		table.getIndexes().remove("events_2024_local_idx");
		table.getColumns().get("note").setDefaultValue("'n/a'");
		table.getColumns().get("note").getSpecifics().put(Postgres100TableReader.PARTITION_LOCAL_NOT_NULL_SPECIFIC,
				"true");
		table.getColumns().get("note").getSpecifics().put(Postgres100TableReader.PARTITION_LOCAL_DEFAULT_SPECIFIC,
				"true");
		// the parent has a default and the partition has none
		table.getColumns().get("id").getSpecifics().put(Postgres100TableReader.PARTITION_LOCAL_DEFAULT_SPECIFIC,
				"true");
		assertEquals("""
				CREATE: CREATE TABLE public.events_2024 PARTITION OF public.events
				(
					  note WITH OPTIONS NOT NULL DEFAULT 'n/a'
				)
				FOR VALUES FROM ('2024-01-01') TO ('2025-01-01')
				---
				ALTER: ALTER TABLE public.events_2024 ALTER COLUMN id DROP DEFAULT""",
				text(create(DialectHolder.postgreSQL110, table)));
	}

	@Test
	void writesSubPartitionAndOtherBounds() {
		Table table = partition(DialectHolder.postgreSQL110);
		table.getConstraints().remove("events_2024_local_check");
		table.getIndexes().remove("events_2024_local_idx");
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.List);
		table.getPartitioning().getPartitioningColumns().add("note");
		assertEquals("""
				CREATE: CREATE TABLE public.events_2024 PARTITION OF public.events
				FOR VALUES FROM ('2024-01-01') TO ('2025-01-01')
				PARTITION BY LIST ( note )""", text(create(DialectHolder.postgreSQL110, table)));
		table.setPartitioning(null);
		table.getPartitionParent().setLowValue((String) null);
		table.getPartitionParent().setHighValue("'JP', 'KR'");
		assertTrue(text(create(DialectHolder.postgreSQL110, table)).endsWith("\nFOR VALUES IN ('JP', 'KR')"));
		table.getPartitionParent().setHighValue((String) null);
		table.getSpecifics().put(Postgres100TableReader.PARTITION_BOUND_SPECIFIC, "DEFAULT");
		assertTrue(text(create(DialectHolder.postgreSQL110, table)).endsWith(" PARTITION OF public.events\nDEFAULT"));
		table.getSpecifics().put(Postgres100TableReader.PARTITION_BOUND_SPECIFIC,
				"FOR VALUES WITH (modulus 4, remainder 1)");
		assertTrue(text(create(DialectHolder.postgreSQL110, table))
				.endsWith("\nFOR VALUES WITH (modulus 4, remainder 1)"));
		table.getSpecifics().remove(Postgres100TableReader.PARTITION_BOUND_SPECIFIC);
		assertThrows(IllegalArgumentException.class, () -> create(DialectHolder.postgreSQL110, table));
	}

	@Test
	void postgres10KeepsPartitionIndexesAndRejectsElevenBounds() {
		// PostgreSQL 10 has no indexes or primary keys on partitioned tables, so
		// they are always the partition's own.
		Table table = partition(DialectHolder.postgreSQL100);
		table.getConstraints().get("events_2024_pkey").getSpecifics().remove(INHERITED);
		table.getIndexes().get("events_2024_pkey").getSpecifics().remove(INHERITED);
		table.getIndexes().get("events_2024_note_idx").getSpecifics().remove(INHERITED);
		table.getIndexes().remove("events_2024_local_idx");
		assertEquals("""
				CREATE: CREATE TABLE public.events_2024 PARTITION OF public.events
				(
					  CONSTRAINT events_2024_pkey PRIMARY KEY ( id, created_at )
					, CONSTRAINT events_2024_local_check CHECK ((id > 0) )
				)
				FOR VALUES FROM ('2024-01-01') TO ('2025-01-01')
				---
				CREATE: CREATE INDEX IF NOT EXISTS events_2024_note_idx ON public.events_2024 ( note )""",
				text(create(DialectHolder.postgreSQL100, table)));
		table.getSpecifics().put(Postgres100TableReader.PARTITION_BOUND_SPECIFIC, "DEFAULT");
		assertThrows(IllegalArgumentException.class, () -> create(DialectHolder.postgreSQL100, table));
		table.getSpecifics().put(Postgres100TableReader.PARTITION_BOUND_SPECIFIC,
				"FOR VALUES WITH (modulus 4, remainder 1)");
		assertThrows(IllegalArgumentException.class, () -> create(DialectHolder.postgreSQL100, table));
	}

	@Test
	void postgres18LeavesOutInheritedNotNullConstraints() {
		Table table = partition(DialectHolder.postgreSQL180);
		table.getConstraints().remove("events_2024_local_check");
		table.getIndexes().remove("events_2024_local_idx");
		table.getConstraints().addNotNullConstraint("events_id_not_null", table.getColumns().get("id")).getSpecifics()
				.put(INHERITED, "true");
		table.getConstraints().addNotNullConstraint("events_2024_note_not_null", table.getColumns().get("note"));
		assertEquals("""
				CREATE: CREATE TABLE public.events_2024 PARTITION OF public.events
				(
					  CONSTRAINT events_2024_note_not_null NOT NULL note
				)
				FOR VALUES FROM ('2024-01-01') TO ('2025-01-01')""", text(create(DialectHolder.postgreSQL180, table)));
	}

	@Test
	void keepsOrdinaryTables() {
		Table table = partition(DialectHolder.postgreSQL110);
		table.setPartitionParent(null);
		String sql = text(create(DialectHolder.postgreSQL110, table));
		assertTrue(sql.startsWith("CREATE: CREATE TABLE public.events_2024\n(\n\t  id INT NOT NULL"), sql);
		assertTrue(sql.contains("CONSTRAINT events_2024_pkey PRIMARY KEY"), sql);
	}

	static Table partition(Dialect dialect) {
		Table table = new Table("events_2024");
		table.setSchemaName("public");
		table.setDialect(dialect);
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("created_at", c -> c.setDataType(DataType.DATE).setNotNull(true));
		table.getColumns().add("note", c -> c.setDataType(DataType.VARCHAR).setLength(10));
		table.getColumns().forEach(c -> c.getSpecifics().put(INHERITED, "true"));
		table.getConstraints()
				.addUniqueConstraint("events_2024_pkey", true, table.getColumns().get("id"),
						table.getColumns().get("created_at"))
				.getSpecifics().put(INHERITED, "true");
		table.getConstraints().addCheckConstraint("events_note_check", "(note <> '')").getSpecifics().put(INHERITED,
				"true");
		table.getConstraints().addCheckConstraint("events_2024_local_check", "(id > 0)");
		table.getIndexes().add("events_2024_pkey", true, table.getColumns().get("id"),
				table.getColumns().get("created_at")).getSpecifics().put(INHERITED, "true");
		table.getIndexes().add("events_2024_note_idx", table.getColumns().get("note")).getSpecifics().put(INHERITED,
				"true");
		table.getIndexes().add("events_2024_local_idx", table.getColumns().get("created_at"));
		Table parent = new Table("events");
		parent.setSchemaName("public");
		table.setPartitionParent(parent, "'2024-01-01'", "'2025-01-01'");
		return table;
	}

	static List<SqlOperation> create(Dialect dialect, Table table) {
		return dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
	}

	static String text(List<SqlOperation> operations) {
		return operations.stream().map(o -> o.getSqlType() + ": " + o.getSqlText())
				.collect(Collectors.joining("\n---\n")).replace("\r", "");
	}
}
