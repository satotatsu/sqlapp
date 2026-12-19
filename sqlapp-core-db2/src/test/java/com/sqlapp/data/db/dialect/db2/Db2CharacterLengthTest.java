/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.db2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.CharacterLengthSupport;
import com.sqlapp.data.db.dialect.CharacterLengths;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Character-counted lengths from another product are declared as CODEUNITS32.
 */
class Db2CharacterLengthTest {

	private static Column oracleColumn(final DataType type, final long length) {
		final Schema schema = new Schema("APP").setCharacterSemantics(CharacterSemantics.Char);
		final Table table = new Table("T");
		schema.getTables().add(table);
		final Column column = new Column("C").setDataType(type).setLength(length);
		table.getColumns().add(column);
		return column;
	}

	@Test
	void db2_105DeclaresCodeUnits32() {
		assertEquals(CharacterLengthSupport.DECLARED_UNIT,
				DialectHolder.Db2_1050Dialect.getCharacterLengthSupport(DataType.VARCHAR));
		assertEquals("VARCHAR(10 CODEUNITS32)", DialectHolder.Db2_1110Dialect.createSqlBuilder()
				.addTypeDefinition(oracleColumn(DataType.VARCHAR, 10)).toString());
		assertEquals("CHAR(3 CODEUNITS32)", DialectHolder.Db2_1050Dialect.createSqlBuilder()
				.addTypeDefinition(oracleColumn(DataType.CHAR, 3)).toString());
	}

	@Test
	void conversionRecordsTheStringUnits() {
		final Column column = oracleColumn(DataType.VARCHAR, 10);
		final var result = CharacterLengths.convert(column, null, DialectHolder.Db2_1210Dialect);
		assertEquals(CharacterLengths.Treatment.DECLARED_UNIT, result.treatment());
		assertFalse(result.reported());
		assertEquals("CODEUNITS32", column.getStringUnits());
		assertEquals("VARCHAR(10 CODEUNITS32)", result.targetType());
	}

	@Test
	void db2Before105CountsBytesAndIsReported() {
		assertEquals(CharacterLengthSupport.BYTES,
				DialectHolder.Db2_970Dialect.getCharacterLengthSupport(DataType.VARCHAR));
		final Column column = oracleColumn(DataType.VARCHAR, 10);
		assertEquals("VARCHAR(10)",
				DialectHolder.Db2_970Dialect.createSqlBuilder().addTypeDefinition(column).toString());
		final var result = CharacterLengths.convert(column, null, DialectHolder.Db2_970Dialect);
		assertEquals(CharacterLengths.Treatment.NOT_REPRESENTABLE, result.treatment());
		assertTrue(result.message().contains("lengths count bytes"), result.message());
		assertNull(column.getStringUnits());
	}

	@Test
	void byteLengthsAreKept() {
		final Column column = oracleColumn(DataType.VARCHAR, 10).setCharacterSemantics(CharacterSemantics.Byte);
		assertEquals("VARCHAR(10)",
				DialectHolder.Db2_1210Dialect.createSqlBuilder().addTypeDefinition(column).toString());
	}
}
