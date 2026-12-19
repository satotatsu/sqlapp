/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package com.sqlapp.jdbc.sql.count;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CountSqlConverterTest {

	private static final CountSqlSyntax STANDARD = CountSqlSyntax.standard();

	private static CountSqlConversion convert(final String sql) {
		return CountSqlConverter.convert(sql, STANDARD);
	}

	private static UnsupportedCountStructure refused(final String sql, final CountSqlSyntax syntax) {
		return assertThrows(UnsupportedCountSqlException.class, () -> CountSqlConverter.convert(sql, syntax))
				.getStructure();
	}

	private static long markers(final String sql) {
		return sql.chars().filter(c -> c == '?').count();
	}

	@Test
	void wrapsPlainSelect() {
		final CountSqlConversion conversion = convert("SELECT a, b FROM t WHERE c = ?");
		assertEquals("SELECT COUNT(*) FROM (\nSELECT a, b FROM t WHERE c = ?\n) sqlapp_count", conversion.sql());
		assertEquals(CountSqlStrategy.DERIVED_TABLE, conversion.strategy());
	}

	@Test
	void removesBindFreeOuterOrderByAndFinalTerminator() {
		final CountSqlConversion conversion = convert("SELECT a FROM t WHERE c = ? ORDER BY a DESC, b;");
		assertEquals("SELECT COUNT(*) FROM (\nSELECT a FROM t WHERE c = ?\n) sqlapp_count", conversion.sql());
		assertEquals(CountSqlStrategy.DERIVED_TABLE_ORDER_BY_REMOVED, conversion.strategy());
		assertEquals(1, markers(conversion.sql()));
	}

	@Test
	void retainsOrderByWithBindsWhenDialectAllowsIt() {
		final String sql = "SELECT a FROM t WHERE c = ? ORDER BY CASE WHEN a = ? THEN 0 ELSE 1 END";
		final CountSqlConversion conversion = convert(sql);
		assertTrue(conversion.sql().contains("ORDER BY CASE WHEN a = ?"));
		assertEquals(CountSqlStrategy.DERIVED_TABLE_ORDER_BY_RETAINED, conversion.strategy());
		assertEquals(markers(sql), markers(conversion.sql()));
	}

	@Test
	void refusesOrderByWithBindsWhenDialectForbidsIt() {
		final CountSqlSyntax syntax = CountSqlSyntax.builder().orderByAllowedInDerivedTable(false).build();
		assertEquals(UnsupportedCountStructure.ORDER_BY_NOT_REMOVABLE,
				refused("SELECT a FROM t ORDER BY CASE WHEN a = ? THEN 0 END", syntax));
	}

	@Test
	void retainsOrderingUsedByRowLimits() {
		for (final String sql : new String[] { "SELECT a FROM t ORDER BY a LIMIT ? OFFSET ?",
				"SELECT a FROM t ORDER BY a OFFSET 10 ROWS FETCH NEXT 5 ROWS ONLY",
				"SELECT TOP 5 a FROM t ORDER BY a", "SELECT a FROM t WHERE ROWNUM <= 3 ORDER BY a" }) {
			final CountSqlConversion conversion = convert(sql);
			assertEquals(CountSqlStrategy.DERIVED_TABLE_ORDER_BY_RETAINED, conversion.strategy(), sql);
			assertTrue(conversion.sql().contains(sql), sql);
		}
	}

	@Test
	void keepsWindowAndOrderedAggregateOrdering() {
		final String sql = "SELECT a, ROW_NUMBER() OVER (ORDER BY b) rn,"
				+ " LISTAGG(c, ',') WITHIN GROUP (ORDER BY c) l FROM t GROUP BY a, b";
		final CountSqlConversion conversion = convert(sql);
		assertEquals(CountSqlStrategy.DERIVED_TABLE, conversion.strategy());
		assertTrue(conversion.sql().contains("OVER (ORDER BY b)"));
	}

	@Test
	void keywordsInLiteralsCommentsAndQuotedIdentifiersAreNotStructure() {
		final String sql = "SELECT 'ORDER BY x; FOR UPDATE' AS \"ORDER BY\", a -- ORDER BY a; LIMIT\n"
				+ "FROM t /* UNION SELECT INTO */ WHERE b = 'it''s ?'";
		final CountSqlConversion conversion = convert(sql);
		assertEquals(CountSqlStrategy.DERIVED_TABLE, conversion.strategy());
		assertTrue(conversion.sql().startsWith("SELECT COUNT(*) FROM (\n" + sql));
	}

	@Test
	void trailingLineCommentDoesNotHideTheWrapper() {
		final CountSqlConversion conversion = convert("SELECT a FROM t -- trailing");
		assertTrue(conversion.sql().endsWith("-- trailing\n) sqlapp_count"));
	}

	@Test
	void preservesSetOperationsDistinctAndGrouping() {
		for (final String sql : new String[] { "SELECT a FROM t UNION SELECT a FROM u",
				"SELECT a FROM t UNION ALL SELECT a FROM u", "SELECT DISTINCT a FROM t",
				"SELECT a, COUNT(*) c FROM t GROUP BY a HAVING COUNT(*) > ?",
				"(SELECT a FROM t) UNION (SELECT a FROM u)" }) {
			final CountSqlConversion conversion = convert(sql);
			assertEquals("SELECT COUNT(*) FROM (\n" + sql + "\n) sqlapp_count", conversion.sql(), sql);
		}
	}

	@Test
	void removesOrderByAfterSetOperation() {
		final CountSqlConversion conversion = convert("SELECT a FROM t UNION SELECT a FROM u ORDER BY 1");
		assertEquals("SELECT COUNT(*) FROM (\nSELECT a FROM t UNION SELECT a FROM u\n) sqlapp_count",
				conversion.sql());
	}

	@Test
	void refusesUnsupportedStructures() {
		assertEquals(UnsupportedCountStructure.COMMON_TABLE_EXPRESSION,
				refused("WITH x AS (SELECT 1 a) SELECT a FROM x", STANDARD));
		assertEquals(UnsupportedCountStructure.MULTIPLE_STATEMENTS,
				refused("SELECT a FROM t; SELECT b FROM u", STANDARD));
		assertEquals(UnsupportedCountStructure.NOT_A_QUERY, refused("DELETE FROM t", STANDARD));
		assertEquals(UnsupportedCountStructure.NOT_A_QUERY, refused("VALUES (1)", STANDARD));
		assertEquals(UnsupportedCountStructure.SELECT_INTO, refused("SELECT a INTO u FROM t", STANDARD));
		assertEquals(UnsupportedCountStructure.LOCKING_OR_FOR_CLAUSE,
				refused("SELECT a FROM t FOR UPDATE", STANDARD));
		assertEquals(UnsupportedCountStructure.LOCKING_OR_FOR_CLAUSE,
				refused("SELECT a FROM t LOCK IN SHARE MODE", STANDARD));
		assertEquals(UnsupportedCountStructure.HINT, refused("SELECT /*+ INDEX(t) */ a FROM t", STANDARD));
		assertEquals(UnsupportedCountStructure.HINT, refused("SELECT a FROM t OPTION (RECOMPILE)", STANDARD));
		assertEquals(UnsupportedCountStructure.AMBIGUOUS_ORDER_BY,
				refused("SELECT a FROM t ORDER BY a UNION SELECT a FROM u", STANDARD));
		assertEquals(UnsupportedCountStructure.MALFORMED_SQL, refused("SELECT 'open FROM t", STANDARD));
		assertEquals(UnsupportedCountStructure.MALFORMED_SQL, refused("SELECT (a FROM t", STANDARD));
		assertEquals(UnsupportedCountStructure.EMPTY_SQL, refused("  -- nothing\n ;", STANDARD));
		assertEquals(UnsupportedCountStructure.UNSUPPORTED_DIALECT, refused("SELECT a FROM t", null));
	}

	@Test
	void theLastWordOfAnExpressionIsNotAnAlias() {
		for (final String item : new String[] { "CASE WHEN a = 1 THEN 0 END", "a IS NULL", "a OR b", "NULL", "TRUE",
				"FALSE" }) {
			final String sql = "SELECT " + item + ", " + item + " FROM t";
			try {
				convert(sql);
			} catch (final UnsupportedCountSqlException e) {
				assertEquals(UnsupportedCountStructure.UNNAMED_COLUMN, e.getStructure(), sql);
			}
		}
	}

	@Test
	void refusesDuplicateProjectionNames() {
		assertEquals(UnsupportedCountStructure.DUPLICATE_COLUMN,
				refused("SELECT t.id, u.id FROM t JOIN u ON t.id = u.id", STANDARD));
		assertEquals(UnsupportedCountStructure.DUPLICATE_COLUMN,
				refused("SELECT a AS x, b x FROM t", STANDARD));
		// Distinct aliases resolve the duplicate.
		convert("SELECT t.id AS t_id, u.id AS u_id FROM t JOIN u ON t.id = u.id");
		final CountSqlSyntax lenient = CountSqlSyntax.builder().duplicateColumnNamesAllowed(true).build();
		CountSqlConverter.convert("SELECT t.id, u.id FROM t JOIN u ON t.id = u.id", lenient);
	}

	@Test
	void unnamedColumnsDependOnDialect() {
		convert("SELECT COUNT(*) FROM t");
		final CountSqlSyntax strict = CountSqlSyntax.builder().unnamedColumnsAllowed(false).build();
		assertEquals(UnsupportedCountStructure.UNNAMED_COLUMN, refused("SELECT COUNT(*) FROM t", strict));
		assertEquals(UnsupportedCountStructure.UNNAMED_COLUMN, refused("SELECT a + 1 FROM t", strict));
		CountSqlConverter.convert("SELECT COUNT(*) AS c, a, t.b, a + 1 d FROM t GROUP BY a, t.b", strict);
	}

	@Test
	void dialectLexicalRules() {
		final CountSqlSyntax mysql = CountSqlSyntax.builder().backslashEscapes(true)
				.backtickQuotedIdentifiers(true).hashLineComments(true).build();
		CountSqlConversion conversion = CountSqlConverter
				.convert("SELECT `order` FROM t WHERE a = 'x\\' ORDER BY y' # ORDER BY\nORDER BY `order`", mysql);
		assertEquals(CountSqlStrategy.DERIVED_TABLE_ORDER_BY_REMOVED, conversion.strategy());
		assertTrue(conversion.sql().contains("'x\\' ORDER BY y'"));

		final CountSqlSyntax postgres = CountSqlSyntax.builder().dollarQuotedStrings(true).nestedBlockComments(true)
				.build();
		conversion = CountSqlConverter.convert(
				"SELECT $tag$ ORDER BY ; $tag$ AS v, E'\\' ORDER BY' w /* a /* nested */ ORDER BY */ FROM t", postgres);
		assertEquals(CountSqlStrategy.DERIVED_TABLE, conversion.strategy());

		final CountSqlSyntax sqlServer = CountSqlSyntax.builder().countExpression("COUNT_BIG(*)")
				.bracketQuotedIdentifiers(true).orderByAllowedInDerivedTable(false).build();
		conversion = CountSqlConverter.convert("SELECT [order by] FROM [t] ORDER BY [order by]", sqlServer);
		assertEquals("SELECT COUNT_BIG(*) FROM (\nSELECT [order by] FROM [t]\n) sqlapp_count", conversion.sql());

		final CountSqlSyntax oracle = CountSqlSyntax.builder().alternativeQuoting(true).build();
		conversion = CountSqlConverter.convert("SELECT q'[ it's ORDER BY ]' v FROM dual ORDER BY 1", oracle);
		assertEquals("SELECT COUNT(*) FROM (\nSELECT q'[ it's ORDER BY ]' v FROM dual\n) sqlapp_count",
				conversion.sql());
	}
}
