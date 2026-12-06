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

package com.sqlapp.data.db.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.sqlapp.AbstractTest;
import com.sqlapp.util.FileUtils;

public class ReaderUtilsTest extends AbstractTest {

	@Test
	public void testGetViewStatement() {
		final String input = FileUtils.getResource(this, "create_view1.sql");
		final String expected = FileUtils.getResource(this, "create_view_statement1.sql");
		assertEquals(expected, ReaderUtils.getViewStatement(input));
	}

	@Test
	public void testGetViewStatementWithAliases() {
		// The first AS after the view name starts the query, not an alias in it.
		assertEquals("SELECT COUNT(*) AS n FROM dbo.items AS i", ReaderUtils
				.getViewStatement("CREATE VIEW dbo.counts_as AS SELECT COUNT(*) AS n FROM dbo.items AS i"));
		assertEquals("SELECT id FROM t", ReaderUtils.getViewStatement("create view v_bas\nAS\nSELECT id FROM t;"));
	}
}
