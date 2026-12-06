/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.defaultvalue.CheckConditionMigration;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration;
import com.sqlapp.data.schemas.Column;

/** CHECK conditions between products, without a database. */
class CheckConditionMigrationTest {
	private static final Dialect SQL_SERVER = dialect("Microsoft SQL Server", 16, 0);
	private static final Dialect POSTGRES = dialect("PostgreSQL", 17, 0);
	private static final Dialect MYSQL = dialect("MySQL", 8, 4);
	private static final Dialect ORACLE = dialect("Oracle", 23, 0);
	private static final List<Column> COLUMNS = List.of(new Column("qty").setDataType(DataType.INT),
			new Column("status").setDataType(DataType.CHAR), new Column("name").setDataType(DataType.VARCHAR),
			new Column("active").setDataType(DataType.BOOLEAN), new Column("Due").setDataType(DataType.DATE));

	private static Dialect dialect(final String name, final int major, final int minor) {
		return DialectResolver.getInstance().getDialect(name, major, minor, 0);
	}

	private static CheckConditionMigration.Result convert(final Dialect source, final String sql,
			final Dialect target) {
		return CheckConditionMigration.convert(sql, COLUMNS, source, target, List.of());
	}

	@Test
	void mysqlStoredFormsAndOracle() {
		final var mysql = convert(MYSQL, "((`qty` > 0) and (`status` in (_utf8mb4'A',_utf8mb4'B')))", ORACLE);
		// Oracle folds unquoted names to upper case, so lower-case names are quoted
		// as in its CREATE TABLE.
		assertEquals("(\"qty\" > 0) AND (\"status\" IN ('A', 'B'))", mysql.targetExpression(), mysql.toString());
		final var negated = convert(SQL_SERVER, "([qty] NOT BETWEEN (1) AND (5) AND [status] NOT IN ('X'))", MYSQL);
		assertEquals("qty NOT BETWEEN (1) AND (5) AND status NOT IN ('X')", negated.targetExpression());
	}

	@Test
	void booleanColumnsAndQuotedNames() {
		// SQL Server bit compared with 1 becomes a boolean literal on PostgreSQL.
		assertEquals("active = TRUE OR qty IS NULL",
				convert(SQL_SERVER, "([active]=(1) OR [qty] IS NULL)", POSTGRES).targetExpression());
		assertEquals("\"Due\" IS NOT NULL", convert(SQL_SERVER, "([Due] IS NOT NULL)", POSTGRES).targetExpression());
	}

	@Test
	void unsupportedPartsAreNamed() {
		final var ilike = convert(POSTGRES, "((name)::text ~~* 'n%'::text)", SQL_SERVER);
		assertNull(ilike.targetExpression());
		assertFalse(ilike.converted());
		final var unknown = convert(SQL_SERVER, "(isnumeric([name])=(1))", POSTGRES);
		assertEquals("isnumeric()", unknown.unsupported());
		final var other = convert(SQL_SERVER, "([missing]>(0))", POSTGRES);
		assertEquals("[missing]", other.unsupported());
	}

	@Test
	void functionMappingsApply() {
		final var result = CheckConditionMigration.convert("([dbo].[is_code]([name])=(1))", COLUMNS, SQL_SERVER,
				POSTGRES, List.of(new DefaultValueMigration.Mapping.Function("dbo.is_code", "public.is_code")));
		assertEquals("public.is_code(name) = (1)", result.targetExpression());
		assertEquals(List.of("function mapping dbo.is_code -> public.is_code"), result.mappings());
	}

	@Test
	void sameProductIsKept() {
		assertEquals("([qty]>(0))", convert(SQL_SERVER, "([qty]>(0))", SQL_SERVER).targetExpression());
	}

	@Test
	void equivalentForms() {
		assertTrue(CheckConditionMigration.equivalent("status IN ('A', 'B')", "([status]='B' OR [status]='A')", COLUMNS,
				SQL_SERVER));
		assertTrue(CheckConditionMigration.equivalent("qty BETWEEN 0 AND 100", "([qty]>=(0) AND [qty]<=(100))", COLUMNS,
				SQL_SERVER));
		assertTrue(CheckConditionMigration.equivalent("(qty > 0)", "((qty > 0))", COLUMNS, POSTGRES));
		assertFalse(CheckConditionMigration.equivalent("qty > 0", "qty > 1", COLUMNS, POSTGRES));
	}
}
