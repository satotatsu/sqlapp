/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.dialect.clickhouse.sql.ClickHouseInsertRowsFactory;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryCodec;
import com.sqlapp.data.schemas.*;

class ClickHouseInsertRowsTest {
	@Test
	void nativeRowsUseOneTypedSelectPerRowAndKeepColumnAwareBindings() {
		var table = table();
		add(table, 1);
		add(table, 2);
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var parameters = registry.createSqlNodes(table, SqlType.INSERT_ROWS).getFirst().eval(table.getRows());
		String sql = parameters.getSql();
		assertTrue(sql.contains("UNION ALL"), sql);
		assertFalse(sql.matches("(?is).*\\bVALUES\\b.*"), sql);
		assertEquals(2, sql.split("format\\('RowBinary'", -1).length - 1);
		assertEquals(4, parameters.getParameterSize());
		var bindings = parameters.getBindParameters().stream().flatMap(holder -> holder.stream()).toList();
		assertEquals(List.of("id", "tags", "id", "tags"), bindings.stream().map(b -> b.getColumn().getName()).toList());
		assertSame(table.getColumns().get("tags"), bindings.get(1).getColumn());
		assertArrayEquals((byte[]) table.getRows().get(1).get("tags"), (byte[]) bindings.get(3).getValue());
	}

	@Test
	void groupedBindingsRefreshOnlyWhenRowShapeIsUnchanged() {
		var table = table();
		add(table, 1);
		add(table, 2);
		var node = DialectHolder.defaultDialect.createSqlFactoryRegistry().createSqlNodes(table, SqlType.INSERT_ROWS)
				.getFirst();
		var parameters = node.eval(table.getRows());
		table.getRows().getFirst().put("id", 7);
		byte[] updated = ClickHouseNativeBinaryCodec.pack("Array(UInt64)", new byte[] { 1, 7, 0, 0, 0, 0, 0, 0, 0 });
		table.getRows().getFirst().put("tags", updated);
		assertTrue(node.reEval(table.getRows(), parameters));
		assertEquals(7, parameters.getBindParameters().getFirst().stream().findFirst().orElseThrow().getValue());
		assertArrayEquals(updated, (byte[]) parameters.getBindParameters().getFirst().stream().skip(1).findFirst()
				.orElseThrow().getValue());
		table.getRows().remove(1);
		assertFalse(node.reEval(table.getRows(), parameters));
		assertEquals(2, node.eval(table.getRows()).getParameterSize());
	}

	@Test
	void scalarOnlyRowsUseLiteralSelectsWithoutAnUnsupportedDummyTable() {
		var table = table();
		table.getColumns().remove("tags");
		for (int id : List.of(1, 2)) {
			var row = table.newRow();
			row.put("id", id);
			table.getRows().add(row);
		}
		var parameters = DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSqlNodes(table, SqlType.INSERT_ROWS).getFirst().eval(table.getRows());
		assertEquals(2, parameters.getParameterSize());
		assertTrue(parameters.getSql().contains("UNION ALL"), parameters.getSql());
		assertFalse(parameters.getSql().matches("(?is).*\\bFROM\\b.*"), parameters.getSql());
	}

	@Test
	void generatedAndExplicitlyExcludedColumnsDoNotParticipate() {
		var table = table();
		table.getColumns().add(new Column("computed").setDataType(DataType.OTHER).setFormula("[id]"));
		table.getColumns().add(new Column("excluded").setDataType(DataType.OTHER));
		add(table, 1);
		add(table, 2);
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		registry.getTableOptions().setInsertableColumn(c -> !c.getName().equals("excluded"));
		var parameters = registry.createSqlNodes(table, SqlType.INSERT_ROWS).getFirst().eval(table.getRows());
		assertEquals(4, parameters.getParameterSize());
		assertFalse(parameters.getSql().contains("computed"));
		assertFalse(parameters.getSql().contains("excluded"));
	}

	@Test
	void invalidNativeMetadataEmptyRowsAndNoWritableColumnsFailClearly() {
		var table = table();
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var node = registry.createSqlNodes(table, SqlType.INSERT_ROWS).getFirst();
		assertThrows(IllegalArgumentException.class, () -> node.eval(table.getRows()));
		table.getColumns().get("tags").setDataTypeName(null);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.INSERT_ROWS));
		registry.getTableOptions().setInsertableColumn(false);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.INSERT_ROWS));
	}

	@Test
	void aValuesRenderingOverrideCannotSilentlyDropTypeTags() {
		var factory = new ClickHouseInsertRowsFactory();
		factory.setSqlFactoryRegistry(DialectHolder.defaultDialect.createSqlFactoryRegistry());
		factory.setDialect(new ClickHouse(() -> DialectHolder.defaultDialect) {
			@Override
			public boolean supportsValues() {
				return true;
			}
		});
		assertThrows(UnsupportedOperationException.class, () -> factory.createSql(table()));
	}

	private Table table() {
		var table = new Table("events").setSchemaName("db");
		table.setDialect(DialectHolder.defaultDialect);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
		var tags = new Column("tags");
		DialectHolder.defaultDialect.setDbType("Array(UInt64)", null, null, tags);
		table.getColumns().add(tags);
		return table;
	}

	private void add(Table table, int id) {
		var row = table.newRow();
		row.put("id", id);
		row.put("tags", ClickHouseNativeBinaryCodec.pack("Array(UInt64)", new byte[] { 0 }));
		table.getRows().add(row);
	}
}
