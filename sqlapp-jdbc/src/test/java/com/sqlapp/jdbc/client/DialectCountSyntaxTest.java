/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.h2.H2;
import com.sqlapp.data.db.dialect.hsql.Hsql;
import com.sqlapp.data.db.dialect.mysql.MaxDb;
import com.sqlapp.data.db.dialect.mysql.MySql;
import com.sqlapp.data.db.dialect.oracle.Oracle;
import com.sqlapp.data.db.dialect.postgres.Postgres;
import com.sqlapp.data.db.dialect.sqlserver.SqlServer2000;
import com.sqlapp.jdbc.sql.count.CountSqlConversion;
import com.sqlapp.jdbc.sql.count.CountSqlConverter;
import com.sqlapp.jdbc.sql.count.UnsupportedCountSqlException;
import com.sqlapp.jdbc.sql.count.UnsupportedCountStructure;

/**
 * Dialect count wrappers. Structural assertions only; no external database is
 * contacted.
 */
class DialectCountSyntaxTest {

	private static Dialect dialect(final Supplier<Dialect> supplier) {
		return supplier.get();
	}

	private static CountSqlConversion convert(final Dialect dialect, final String sql) {
		return CountSqlConverter.convert(sql, dialect.getCountSqlSyntax());
	}

	@Test
	void sqlServerUsesCountBigAndRefusesIllegalDerivedTables() {
		final Dialect sqlServer = dialect(() -> new SqlServer2000(() -> null) {
		});
		assertEquals("SELECT COUNT_BIG(*) FROM (\nSELECT [id] FROM [t]\n) sqlapp_count",
				convert(sqlServer, "SELECT [id] FROM [t] ORDER BY [id]").sql());
		assertEquals("SELECT COUNT_BIG(*) FROM (\nSELECT TOP (?) id FROM t ORDER BY id\n) sqlapp_count",
				convert(sqlServer, "SELECT TOP (?) id FROM t ORDER BY id").sql());
		assertEquals(UnsupportedCountStructure.ORDER_BY_NOT_REMOVABLE, refused(sqlServer,
				"SELECT id FROM t ORDER BY CASE WHEN id = ? THEN 0 END"));
		assertEquals(UnsupportedCountStructure.UNNAMED_COLUMN, refused(sqlServer, "SELECT COUNT(*) FROM t"));
		assertEquals(UnsupportedCountStructure.COMMON_TABLE_EXPRESSION,
				refused(sqlServer, "WITH x AS (SELECT 1 a) SELECT a FROM x"));
		assertEquals(UnsupportedCountStructure.LOCKING_OR_FOR_CLAUSE,
				refused(sqlServer, "SELECT id FROM t FOR XML PATH"));
	}

	@Test
	void oracleUsesInlineViewWithoutAs() {
		final Dialect oracle = dialect(() -> new Oracle(() -> null) {
		});
		assertEquals("SELECT COUNT(*) FROM (\nSELECT id FROM t WHERE ROWNUM <= ? ORDER BY id\n) sqlapp_count",
				convert(oracle, "SELECT id FROM t WHERE ROWNUM <= ? ORDER BY id").sql());
		assertEquals("SELECT COUNT(*) FROM (\nSELECT q'[x ORDER BY]' v FROM dual\n) sqlapp_count",
				convert(oracle, "SELECT q'[x ORDER BY]' v FROM dual ORDER BY 1").sql());
	}

	@Test
	void postgresMysqlH2AndHsqlUseDerivedTableAlias() {
		for (final Dialect dialect : new Dialect[] { dialect(() -> new Postgres(() -> null) {
		}),
				dialect(() -> new MySql(() -> null) {
		}), dialect(() -> new H2(() -> null) {
		}),
				dialect(() -> new Hsql(() -> null) {
		}) }) {
			assertEquals("SELECT COUNT(*) FROM (\nSELECT id FROM t\n) sqlapp_count",
					convert(dialect, "SELECT id FROM t ORDER BY id").sql(), dialect.toString());
		}
		final Dialect mysql = dialect(() -> new MySql(() -> null) {
		});
		assertEquals("SELECT COUNT(*) FROM (\nSELECT `limit` FROM t WHERE a = 'x\\' LIMIT'\n) sqlapp_count",
				convert(mysql, "SELECT `limit` FROM t WHERE a = 'x\\' LIMIT' ORDER BY 1").sql());
	}

	@Test
	void dialectsWithoutTestedWrapperAreUnsupported() {
		assertNull(new Dialect(() -> null) {
		}.getCountSqlSyntax());
		assertNull(new MaxDb(() -> null) {
		}.getCountSqlSyntax());
		assertEquals(UnsupportedCountStructure.UNSUPPORTED_DIALECT,
				refused(new Dialect(() -> null) {
		}, "SELECT 1 FROM t"));
	}

	private static UnsupportedCountStructure refused(final Dialect dialect, final String sql) {
		return assertThrows(UnsupportedCountSqlException.class, () -> convert(dialect, sql)).getStructure();
	}
}
