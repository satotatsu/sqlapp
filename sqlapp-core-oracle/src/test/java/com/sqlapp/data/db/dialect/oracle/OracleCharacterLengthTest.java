/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.CharacterLengthSupport;
import com.sqlapp.data.db.dialect.CharacterLengths;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;

/** Oracle declares character-counted lengths from other products as CHAR. */
class OracleCharacterLengthTest {
	private final Dialect dialect = DialectHolder.oracle19cDialect;

	/** A source whose plain lengths count characters, like PostgreSQL. */
	private static final Dialect CHARACTER_SOURCE = new Dialect(() -> null) {
		private static final long serialVersionUID = 1L;

		@Override
		public String getProductName() {
			return "CharacterSource";
		}

		@Override
		public CharacterLengthSupport getCharacterLengthSupport(final DataType dataType) {
			return CharacterLengthSupport.CHARACTERS;
		}
	};

	@Test
	void plainLengthsOfACharacterCountingSourceGetCharSemantics() {
		final Column column = new Column("NAME").setDataType(DataType.VARCHAR).setLength(10);
		final var result = CharacterLengths.convert(column, CHARACTER_SOURCE, dialect);
		assertEquals(CharacterLengths.Treatment.DECLARED_UNIT, result.treatment());
		assertEquals(CharacterSemantics.Char, column.getCharacterSemantics());
		assertEquals("VARCHAR2(10 CHAR)", result.targetType());
	}

	@Test
	void db2CodeUnitsAreDeclaredAsChar() {
		final Column column = new Column("NAME").setDataType(DataType.VARCHAR).setLength(10)
				.setStringUnits("CODEUNITS32");
		assertEquals("VARCHAR2(10 CHAR)", dialect.createSqlBuilder().addTypeDefinition(column).toString());
	}

	@Test
	void unknownUnitsAreLeftToTheDatabaseDefault() {
		final Column column = new Column("NAME").setDataType(DataType.VARCHAR).setLength(10);
		assertEquals(CharacterLengths.Treatment.UNCHANGED, CharacterLengths.convert(column, null, dialect).treatment());
		assertEquals("VARCHAR2(10)", dialect.createSqlBuilder().addTypeDefinition(column).toString());
	}
}
