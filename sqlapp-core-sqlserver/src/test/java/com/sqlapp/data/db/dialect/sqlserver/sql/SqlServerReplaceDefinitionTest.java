/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.DbObject;
import com.sqlapp.data.schemas.Trigger;
import com.sqlapp.data.schemas.View;

/**
 * A changed trigger or view produced no SQL; it is now replaced: CREATE OR
 * ALTER from SQL Server 2016 SP1, DROP and CREATE before.
 */
class SqlServerReplaceDefinitionTest {

	@SuppressWarnings({ "rawtypes", "unchecked" })
	private static List<SqlOperation> diff(final int version, final DbObject original, final DbObject target) {
		final var registry = SqlServerDialectResolver.getInstance().getDialect(version, 0).createSqlFactoryRegistry();
		final var difference = original.diff(target);
		final SqlFactory<?> factory = registry.getSqlFactory(difference);
		return factory.createDiffSql(difference);
	}

	private static Trigger trigger(final String body) {
		final Trigger trigger = new Trigger("t1").setTableName("items").setSchemaName("dbo");
		trigger.setTableSchemaName("dbo");
		trigger.setActionTiming("AFTER");
		trigger.getEventManipulation().add("INSERT");
		trigger.setStatement(body);
		return trigger;
	}

	private static View view(final String body) {
		final View view = new View("v1");
		view.setSchemaName("dbo");
		view.setStatement(body);
		return view;
	}

	@Test
	void createOrAlterFrom2016Sp1() {
		final var sql = diff(16, trigger("INSERT INTO audit SELECT id FROM inserted"),
				trigger("INSERT INTO audit2 SELECT id FROM inserted"));
		assertEquals(1, sql.size(), sql.toString());
		assertTrue(sql.getFirst().getSqlText().startsWith("CREATE OR ALTER TRIGGER dbo.t1"), sql.toString());
		assertTrue(sql.getFirst().getSqlText().contains("audit2"), sql.toString());
		final var views = diff(16, view("SELECT 1 AS x"), view("SELECT 2 AS x"));
		assertEquals(1, views.size(), views.toString());
		assertTrue(views.getFirst().getSqlText().startsWith("CREATE OR ALTER VIEW dbo.v1"), views.toString());
	}

	@Test
	void dropAndCreateBefore2016Sp1() {
		final var sql = diff(12, view("SELECT 1 AS x"), view("SELECT 2 AS x"));
		assertEquals(2, sql.size(), sql.toString());
		assertEquals("DROP VIEW dbo.v1", sql.get(0).getSqlText().trim());
		assertTrue(sql.get(1).getSqlText().startsWith("CREATE VIEW dbo.v1") && sql.get(1).getSqlText().contains("2"),
				sql.toString());
	}
}
