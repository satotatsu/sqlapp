/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.defaultvalue.ViewQueryMigration;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/** View queries between products, without databases. */
class ViewQueryMigrationTest {
	private static final Dialect SQL_SERVER = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 16, 0,
			0);
	private static final Dialect POSTGRES = DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0, 0);
	private static final Dialect MYSQL = DialectResolver.getInstance().getDialect("MySQL", 8, 4, 0);

	private static List<Table> tables() {
		final Table items = new Table("items");
		items.getColumns().add(new Column("id").setDataType(DataType.INT));
		items.getColumns().add(new Column("qty").setDataType(DataType.INT));
		items.getColumns().add(new Column("code").setDataType(DataType.VARCHAR).setLength(10L));
		final Table others = new Table("others");
		others.getColumns().add(new Column("id").setDataType(DataType.INT));
		return List.of(items, others);
	}

	private static ViewQueryMigration.Result convert(final String sql, final Dialect target) {
		return ViewQueryMigration.convert(sql, tables(), SQL_SERVER, target, Map.of("items", "goods"), List.of());
	}

	@Test
	void joinsAggregatesAndRenamedTables() {
		final var result = convert("CREATE VIEW dbo.v AS SELECT i.id, o.id AS other, LEN(i.code) AS size,"
				+ " AVG(i.qty) average FROM dbo.items AS i LEFT OUTER JOIN dbo.others o ON o.id = i.id"
				+ " WHERE i.code LIKE 'a%' GROUP BY i.id, o.id, LEN(i.code) HAVING COUNT(DISTINCT i.qty) > 1",
				POSTGRES);
		assertEquals("SELECT i.id, o.id AS other, LENGTH(i.code) AS size, AVG(i.qty) AS average FROM goods i"
				+ " LEFT OUTER JOIN others o ON o.id = i.id WHERE i.code LIKE 'a%' GROUP BY i.id, o.id,"
				+ " LENGTH(i.code) HAVING COUNT(DISTINCT i.qty) > 1", result.targetQuery(), result.toString());
		assertTrue(result.differences().stream().anyMatch(d -> d.contains("AVG() of integers")), result.toString());
	}

	@Test
	void renamedTableKeepsItsNameAsAlias() {
		assertEquals("SELECT items.id FROM goods items WHERE items.qty > 1",
				convert("SELECT items.id FROM items WHERE items.qty > 1", MYSQL).targetQuery());
	}

	@Test
	void sameProductKeepsTheQueryUnlessTablesAreRenamed() {
		final String query = "SELECT TOP 1 id FROM dbo.items";
		assertEquals(query, ViewQueryMigration.convert(query, tables(), SQL_SERVER, SQL_SERVER, Map.of(), List.of())
				.targetQuery());
		assertEquals("SELECT items.id FROM goods items", ViewQueryMigration
				.convert("SELECT items.id FROM items", tables(), SQL_SERVER, SQL_SERVER, Map.of("items", "goods"),
						List.of())
				.targetQuery());
	}

	@Test
	void unconvertedQueries() {
		for (final var entry : Map.of( //
				"SELECT id FROM items UNION SELECT id FROM others", "UNION", //
				"SELECT id FROM items WHERE id IN (SELECT id FROM others)", "subquery", //
				"SELECT TOP 10 id FROM items", "TOP", //
				"SELECT id FROM items ORDER BY id", "ORDER", //
				"SELECT qty + 1 FROM items", "unnamed expression", //
				"SELECT id FROM missing", "not a transferred table", //
				"SELECT ROW_NUMBER() OVER (ORDER BY id) AS n FROM items", "OVER").entrySet()) {
			final var result = convert(entry.getKey(), POSTGRES);
			assertNull(result.targetQuery(), entry.getKey());
			assertTrue(result.unsupported().contains(entry.getValue()), entry.getKey() + ": " + result.unsupported());
		}
		final var full = convert("SELECT i.id FROM items i FULL JOIN others o ON o.id = i.id", MYSQL);
		assertTrue(full.unsupported().contains("FULL JOIN"), full.toString());
	}
}
