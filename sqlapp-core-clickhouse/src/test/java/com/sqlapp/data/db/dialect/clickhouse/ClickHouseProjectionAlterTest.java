/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class ClickHouseProjectionAlterTest {
	@Test
	void rebuildsScopedPhysicalProjectionNameInOrder() {
		var before = projection();
		assertTrue(alter(before, before.clone()).isEmpty());
		var after = before.clone().setStatement("SELECT id ORDER BY id DESC");
		var sql = alter(before, after);
		assertEquals(2, sql.size());
		assertEquals("ALTER TABLE `db`.`events` DROP PROJECTION `by\\`id`", sql.getFirst());
		assertTrue(sql.getLast().contains("ADD PROJECTION"), sql.toString());
		assertTrue(sql.getLast().contains("`by\\`id` (SELECT id ORDER BY id DESC)"), sql.toString());
	}

	@Test
	void rejectsIncompleteReplacementAndAuthoritativeDefinitions() {
		var before = projection();
		assertThrows(IllegalArgumentException.class, () -> alter(before, before.clone().setStatement((String) null)));
		assertThrows(IllegalArgumentException.class, () -> alter(before, before.clone().setStatement(" \n\t")));
		before.setDefinition("ALTER TABLE db.events ADD PROJECTION p (SELECT id ORDER BY id)");
		assertThrows(IllegalArgumentException.class,
				() -> alter(before, before.clone().setStatement("SELECT id ORDER BY id DESC")));
	}

	@Test
	void rejectsMovingAndUnmodeledChanges() {
		var before = projection();
		assertThrows(UnsupportedOperationException.class, () -> alter(before, before.clone().setTableName("other")));
		assertThrows(UnsupportedOperationException.class,
				() -> alter(before, before.clone().setTableSchemaName("other")));
		var after = before.clone().setStatement("SELECT id ORDER BY id DESC");
		after.getSpecifics().put("unknown.setting", "different");
		assertThrows(UnsupportedOperationException.class, () -> alter(before, after));
	}

	@Test
	void physicalRenamesUseDropAddButScopedIdChangesAreNoOps() {
		var before = projection();
		assertTrue(alter(before, before.clone().setName("changed/logical_id")).isEmpty());
		var after = before.clone().setName("events/renamed");
		after.getSpecifics().put("clickhouse.name", "renamed");
		var sql = alter(before, after);
		assertEquals(2, sql.size());
		assertTrue(sql.getFirst().contains("DROP PROJECTION `by\\`id`"), sql.toString());
		assertTrue(sql.getLast().contains("`renamed` (SELECT id ORDER BY id)"), sql.toString());
		before.getSpecifics().clear();
		before.setName("plain");
		sql = alter(before, before.clone().setName("new_plain"));
		assertTrue(sql.getFirst().contains("DROP PROJECTION `plain`"), sql.toString());
		assertTrue(sql.getLast().contains("`new_plain` (SELECT id ORDER BY id)"), sql.toString());
	}

	private Projection projection() {
		var projection = new Projection("events/by_id").setTableName("events").setTableSchemaName("db");
		projection.setStatement("SELECT id ORDER BY id");
		projection.getSpecifics().put("clickhouse.name", "by`id");
		return projection;
	}

	private List<String> alter(Projection before, Projection after) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(before.diff(after, new DefaultSchemaEqualsHandler()), SqlType.ALTER).stream()
				.map(op -> op.getSqlText()).toList();
	}
}
