/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Trigger;
import com.sqlapp.data.schemas.View;

/**
 * A changed trigger or view in a collection or schema diff produced no SQL on
 * MySQL, H2 and others; it is replaced with DROP and CREATE.
 */
class GenerateDiffSqlChangedDefinitionTest {

	private static Schema schema(final Dialect dialect, final String value) {
		final Schema schema = new Schema("app");
		schema.setDialect(dialect);
		final View view = new View("v1");
		view.setStatement("SELECT " + value + " AS x");
		schema.getViews().add(view);
		final Trigger trigger = new Trigger("t1").setTableName("items");
		trigger.setActionTiming("AFTER");
		trigger.getEventManipulation().add("INSERT");
		trigger.setStatement("INSERT INTO audit VALUES (" + value + ")");
		schema.getTriggers().add(trigger);
		return schema;
	}

	private static String run(final Object original, final Object target, final Dialect dialect) {
		final var command = new GenerateDiffSqlCommand();
		command.setOriginal((com.sqlapp.data.schemas.DbCommonObject<?>) original);
		command.setTarget((com.sqlapp.data.schemas.DbCommonObject<?>) target);
		command.setSqlFactoryRegistry(dialect.createSqlFactoryRegistry());
		command.run();
		return command.getSqlOperations().stream().map(operation -> operation.getSqlText().trim())
				.collect(Collectors.joining("\n;\n"));
	}

	@Test
	void mysqlViewsAndTriggersAreReplaced() {
		final Dialect dialect = com.sqlapp.data.db.dialect.mysql.DialectHolder.mysql800Dialect;
		final String views = run(schema(dialect, "1").getViews(), schema(dialect, "2").getViews(), dialect);
		assertTrue(views.toUpperCase(Locale.ROOT).startsWith("DROP VIEW") && views.contains("SELECT 2 AS x"), views);
		final String triggers = run(schema(dialect, "1").getTriggers(), schema(dialect, "2").getTriggers(), dialect);
		assertTrue(triggers.toUpperCase(Locale.ROOT).startsWith("DROP TRIGGER") && triggers.contains("VALUES (2)"),
				triggers);
		// Unchanged objects still produce nothing.
		assertEquals("", run(schema(dialect, "1").getViews(), schema(dialect, "1").getViews(), dialect));
	}
}
