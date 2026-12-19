/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.informix.sql;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/** The generated upsert of one row. */
class InformixMergeFactoryTest {

	private static Table table() {
		final Table table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true));
		table.setPrimaryKey("PK_ITEM", table.getColumns().get("ID"));
		return table;
	}

	private static String merge(final Table table) {
		return DialectResolver.getInstance().getDialect("Informix", 14, 10).createSqlFactoryRegistry()
				.createSql(table, SqlType.MERGE).get(0).getSqlText().replaceAll("\\s+", " ");
	}

	@Test
	void generatesTheUpsert() {
		final String sql = merge(table());
		assertTrue(sql.contains("MERGE INTO "), sql);
		assertTrue(sql.contains("CAST(/*ID*/0 AS INT8)"), sql);
		assertTrue(sql.contains("CAST(/*CODE*/'' AS VARCHAR(10))"), sql);
		assertTrue(sql.contains("target_.ID = source_.ID"), sql);
	}

	@Test
	void castsSerialKeysToIntegerTypes() {
		final Table serialTable = new Table("ITEM_S");
		serialTable.getColumns().add(new Column("ID").setDataType(DataType.SERIAL).setNotNull(true));
		serialTable.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10));
		serialTable.setPrimaryKey("PK_ITEM_S", serialTable.getColumns().get("ID"));
		final String serialSql = merge(serialTable);
		assertTrue(serialSql.contains("CAST(/*ID*/1 AS INTEGER)"), serialSql);

		final Table bigSerialTable = new Table("ITEM_BS");
		bigSerialTable.getColumns().add(new Column("ID").setDataType(DataType.BIGSERIAL).setNotNull(true));
		bigSerialTable.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10));
		bigSerialTable.setPrimaryKey("PK_ITEM_BS", bigSerialTable.getColumns().get("ID"));
		final String bigSerialSql = merge(bigSerialTable);
		assertTrue(bigSerialSql.contains("CAST(/*ID*/0 AS INT8)"), bigSerialSql);
	}
}
