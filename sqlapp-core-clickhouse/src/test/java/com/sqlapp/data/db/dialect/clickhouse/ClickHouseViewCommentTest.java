/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class ClickHouseViewCommentTest {
	@Test
	void directAndDifferenceCommentsQuoteValuesAndRetainDefinitions() {
		for (Table view : List.of(new View("v`name"), new Mview("v`name"))) {
			view.setSchemaName("db").setDefinition("authoritative native CREATE");
			var target = view.clone().setRemarks("日本語'\\");
			var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
			String expected = "ALTER TABLE `db`.`v\\`name` MODIFY COMMENT '日本語\\'\\\\'";
			assertEquals(expected, registry.createSql(target, SqlType.SET_COMMENT).getFirst().getSqlText());
			var diff = view.diff(target, new DefaultSchemaEqualsHandler());
			assertEquals(expected, registry.createSql(diff, SqlType.ALTER).getFirst().getSqlText());
			assertEquals(expected, registry.createSql(diff).getFirst().getSqlText());
			assertEquals(view.getDefinition(), target.getDefinition());
			var cleared = target.clone().setRemarks(null);
			assertTrue(registry.createSql(target.diff(cleared, new DefaultSchemaEqualsHandler()), SqlType.ALTER)
					.getFirst().getSqlText().endsWith("MODIFY COMMENT ''"));
		}
	}

	@Test
	void noChangeIsEmptyAndUnsupportedChangesRejectTheWholePlan() {
		for (Table view : List.of(new View("v"), new Mview("v"))) {
			view.setSchemaName("db").setDefinition("original CREATE");
			var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
			assertTrue(registry.createSql(view.diff(view.clone(), new DefaultSchemaEqualsHandler()), SqlType.ALTER)
					.isEmpty());
			for (Table changed : List.of(view.clone().setName("other"), view.clone().setSchemaName("other"),
					view.clone().setDefinition("different CREATE"), view.clone().setStatement("SELECT 2"))) {
				changed.setRemarks("new comment");
				assertThrows(UnsupportedOperationException.class,
						() -> registry.createSql(view.diff(changed, new DefaultSchemaEqualsHandler()), SqlType.ALTER));
			}
		}
	}
}
