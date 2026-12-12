/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Trigger;

/**
 * PostgreSQL names the table of a dropped trigger; DROP TRIGGER schema.name is
 * rejected.
 */
class PostgresDropTriggerFactoryTest {

	@Test
	void dropNamesTheTable() {
		final var registry = DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0, null)
				.createSqlFactoryRegistry();
		final Trigger trigger = new Trigger("t1").setTableName("items");
		trigger.setSchemaName("public");
		trigger.setTableSchemaName("public");
		assertEquals("DROP TRIGGER t1 ON public.items",
				registry.createSql(trigger, SqlType.DROP).getFirst().getSqlText());
		trigger.setTableSchemaName("other");
		assertEquals("DROP TRIGGER t1 ON other.items",
				registry.createSql(trigger, SqlType.DROP).getFirst().getSqlText());
	}
}
