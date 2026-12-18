/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Locale;

import org.junit.jupiter.api.Test;

public class CharacterSemanticsTest {

	@Test
	public void testGetDisplayValueLocale() {
		assertEquals("バイト", CharacterSemantics.Byte.getDisplayName(Locale.JAPANESE));
		assertEquals("Byte", CharacterSemantics.Byte.getDisplayName(Locale.CANADA));
	}

	@Test
	public void settingTheSameValueTwiceKeepsIt() {
		final Column column = new Column("c").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR);
		column.setCharacterSemantics(CharacterSemantics.Char);
		column.setCharacterSemantics(CharacterSemantics.Char);
		assertEquals(CharacterSemantics.Char, column.getCharacterSemantics());
		column.setCharacterSemantics((CharacterSemantics) null);
		assertNull(column.getCharacterSemantics());
	}

	@Test
	public void valueEqualToTheInheritedOneIsNotStored() {
		final Schema schema = new Schema("s").setCharacterSemantics(CharacterSemantics.Char);
		final Table table = new Table("t");
		schema.getTables().add(table);
		final Column column = new Column("c").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR);
		table.getColumns().add(column);
		column.setCharacterSemantics(CharacterSemantics.Char);
		assertEquals(CharacterSemantics.Char, column.getCharacterSemantics());
		schema.setCharacterSemantics(CharacterSemantics.Byte);
		assertEquals(CharacterSemantics.Byte, column.getCharacterSemantics());
	}

}
