/**
 * Copyright (C) 2026-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify it under
 * the terms of the GNU Lesser General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option) any
 * later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public License for more
 * details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core. If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.sql.node;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.jdbc.sql.SqlParser;

public class SqlParserTest {
	@Test
	public void test1() {
		Dialect dialect = DialectResolver.getInstance().getDefaultDialect();
		final String sql = """
				MERGE "tableA" AS target_
				USING ( /*VALUES*/VALUES ( '', '', LOCALTIMESTAMP, LOCALTIMESTAMP, 0 )/*END*/ ) AS source_ ( "colb", "colc", "created_at", "updated_at", "lock_version" )
				ON (
					target_."cola" = source_."cola"
				)
				WHEN MATCHED
					THEN UPDATE
						SET "colb" = source_."colb"
						, "colc" = source_."colc"
						, target_."updated_at" =/*update_updated_at*/
						, "lock_version" = source_."lock_version"
				WHEN NOT MATCHED
					THEN INSERT
					(
						"colb"
						, "colc"
						, "created_at"
						, "updated_at"
						, "lock_version"
					)
					VALUES
					(
						source_."colb"
						, source_."colc"
						, COALESCE(/*insert_created_at*/, CURRENT_TIMESTAMP )
						, source_."updated_at"
						, source_."lock_version"
					)
				""";
		Node node = SqlParser.getInstance().parse(dialect, sql);
		for (Node child : node.getChildNodes()) {
			System.out.println(child.getClass().getName() + ":" + child);
		}
		final String expected = """
				MERGE "tableA" AS target_
				USING ( /*VALUES*/VALUES  ) AS source_ ( "colb", "colc", "created_at", "updated_at", "lock_version" )
				ON (
					target_."cola" = source_."cola"
				)
				WHEN MATCHED
					THEN UPDATE
						SET "colb" = source_."colb"
						, "colc" = source_."colc"
						, target_."updated_at" =/*update_updated_at*/
						, "lock_version" = source_."lock_version"
				WHEN NOT MATCHED
					THEN INSERT
					(
						"colb"
						, "colc"
						, "created_at"
						, "updated_at"
						, "lock_version"
					)
					VALUES
					(
						source_."colb"
						, source_."colc"
						, COALESCE(/*insert_created_at*/, CURRENT_TIMESTAMP )
						, source_."updated_at"
						, source_."lock_version"
					)
				""";
		assertEquals(expected, node.toString());
	}
}
