/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.vertica.sql;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/** The generated upsert of one row. */
class VerticaMergeFactoryTest {

	private static Table table() {
		final Table table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true));
		table.setPrimaryKey("PK_ITEM", table.getColumns().get("ID"));
		return table;
	}

	private static String merge(final Table table) {
		return DialectResolver.getInstance().getDialect("Vertica", 12, 0).createSqlFactoryRegistry()
				.createSql(table, SqlType.MERGE).get(0).getSqlText().replaceAll("\\s+", " ");
	}

	@Test
	void generatesTheUpsert() {
		final String sql = merge(table());
		assertTrue(sql.contains("MERGE INTO "), sql);
		assertTrue(sql.contains("CAST(/*ID*/0 AS BIGINT)"), sql);
		assertTrue(sql.contains("CAST(/*CODE*/'' AS VARCHAR(65000))"), sql);
		assertTrue(sql.contains("target_.ID = source_.ID"), sql);
	}

	@Test
	void usesLongVarcharCastWhenLengthExceeds65000() {
		final Table table = new Table("ITEM_LONG");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("BODY").setDataType(DataType.VARCHAR).setLength(70000));
		table.setPrimaryKey("PK_ITEM_LONG", table.getColumns().get("ID"));
		final String sql = merge(table);
		assertTrue(sql.contains("CAST(/*BODY*/'' AS LONG VARCHAR(32000000))"), sql);
	}
}
