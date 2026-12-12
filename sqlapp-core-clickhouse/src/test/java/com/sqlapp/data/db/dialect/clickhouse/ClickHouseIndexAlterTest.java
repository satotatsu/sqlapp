/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class ClickHouseIndexAlterTest {
	@Test
	void replacesExpressionTypeGranularityAndQuotedNameInOrder() {
		var before = index();
		assertTrue(alter(before, before.clone()).isEmpty());
		var after = before.clone().setName("new`index").setStatement("id % 10");
		after.getSpecifics().put("clickhouse.type", "set(100)");
		after.getSpecifics().put("clickhouse.granularity", "2");
		assertEquals(
				List.of("ALTER TABLE `db`.`events` DROP INDEX `old`",
						"ALTER TABLE `db`.`events` ADD INDEX `new\\`index` id % 10 TYPE set(100) GRANULARITY 2"),
				alter(before, after));
	}

	@Test
	void columnBasedIndexUsesSharedDefinitionRenderer() {
		var before = index().setStatement((String) null);
		before.getColumns().add("id");
		var after = before.clone();
		after.getColumns().clear();
		after.getColumns().add("other");
		var sql = alter(before, after);
		assertTrue(sql.getLast().contains("tuple( `other`)"), sql.toString());
		after.getColumns().getFirst().setOrder(Order.Desc);
		assertThrows(UnsupportedOperationException.class, () -> alter(before, after));
		after.getColumns().getFirst().setOrder(Order.Asc);
		after.setStatement("id");
		assertThrows(IllegalArgumentException.class, () -> alter(before, after));
	}

	@Test
	void invalidReplacementFailsBeforeReturningAnyDrop() {
		var before = index();
		for (String expression : List.of("", " \n\t"))
			assertThrows(IllegalArgumentException.class, () -> alter(before, before.clone().setStatement(expression)));
		var after = before.clone();
		after.getSpecifics().put("clickhouse.granularity", "0");
		assertThrows(IllegalArgumentException.class, () -> alter(before, after));
		before.setDefinition("native authoritative definition");
		assertThrows(IllegalArgumentException.class, () -> alter(before, before.clone().setStatement("id+1")));
	}

	@Test
	void movingAndUnsupportedPropertiesAreRejected() {
		var before = index();
		assertThrows(UnsupportedOperationException.class, () -> alter(before, before.clone().setTableName("other")));
		assertThrows(UnsupportedOperationException.class, () -> alter(before, before.clone().setSchemaName("other")));
		assertThrows(UnsupportedOperationException.class, () -> alter(before, before.clone().setUnique(true)));
		var after = before.clone().setStatement("id+1");
		after.getSpecifics().put("unknown.setting", "1");
		assertThrows(UnsupportedOperationException.class, () -> alter(before, after));
	}

	private Index index() {
		var index = new Index("old").setTableName("events").setSchemaName("db").setStatement("id");
		index.getSpecifics().put("clickhouse.type", "minmax");
		return index;
	}

	private List<String> alter(Index before, Index after) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(before.diff(after, new DefaultSchemaEqualsHandler()), SqlType.ALTER).stream()
				.map(operation -> operation.getSqlText()).toList();
	}
}
