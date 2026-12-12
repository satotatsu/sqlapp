/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.defaultvalue.CheckConditionMigration;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.schemas.Column;

/**
 * NULL functions between products: Oracle NVL2, DECODE and NULLIF, SQL Server
 * ISNULL, COALESCE and NULLIF, converted and evaluated on PostgreSQL, MySQL and
 * SQL Server.
 */
class NullFunctionMigrationTest {
	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));
	private static final MySQLContainer MYSQL = ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4"));
	private static final MSSQLServerContainer SQL_SERVER_DB = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());

	private static final Dialect ORACLE = DialectResolver.getInstance().getDialect("Oracle", 23, 0, 0);
	private static final Dialect SQL_SERVER = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 16, 0,
			0);

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(POSTGRES);
		ReusableTestcontainers.start(MYSQL);
		ReusableTestcontainers.start(SQL_SERVER_DB);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(POSTGRES);
		ReusableTestcontainers.stop(MYSQL);
		ReusableTestcontainers.stop(SQL_SERVER_DB);
	}

	private static List<Column> columns() {
		final var columns = new ArrayList<Column>();
		columns.add(new Column("a").setDataType(DataType.INT));
		columns.add(new Column("b").setDataType(DataType.INT));
		columns.add(new Column("s").setDataType(DataType.VARCHAR).setLength(10L));
		return columns;
	}

	/** Expression, and its values for the four rows. */
	private static final Map<String, String> ORACLE_EXPRESSIONS = Map.of( //
			"NVL2(a, 'set', 'unset')", "set|unset|set|set", //
			"DECODE(a, 1, 'one', 2, 'two', NULL, 'none', 'other')", "one|none|two|other", //
			"NULLIF(a, 0)", "1|null|2|9");
	private static final Map<String, String> SQL_SERVER_EXPRESSIONS = Map.of( //
			"ISNULL(a, b)", "1|7|2|9", //
			"COALESCE(s, 'none')", "a||none|b", //
			"NULLIF(s, '')", "a|null|null|b");

	private static String values(final JdbcDatabaseContainer<?> container, final String expression)
			throws Exception {
		try (Connection connection = container.createConnection(""); var statement = connection.createStatement()) {
			final var values = new ArrayList<String>();
			try (var rows = statement.executeQuery("SELECT " + expression + " FROM nf ORDER BY id")) {
				while (rows.next()) {
					values.add(String.valueOf(rows.getString(1)));
				}
			}
			return String.join("|", values);
		}
	}

	private static void table(final JdbcDatabaseContainer<?> container) throws Exception {
		try (Connection connection = container.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("DROP TABLE IF EXISTS nf");
			statement.execute("CREATE TABLE nf (id int NOT NULL PRIMARY KEY, a int, b int, s varchar(10))");
			statement.execute("INSERT INTO nf VALUES (1, 1, 5, 'a'), (2, NULL, 7, ''), (3, 2, NULL, NULL),"
					+ " (4, 9, NULL, 'b')");
		}
	}

	private static void check(final Dialect source, final Map<String, String> expressions,
			final JdbcDatabaseContainer<?> container) throws Exception {
		final Dialect target;
		try (Connection connection = container.createConnection("")) {
			target = DialectResolver.getInstance().getDialect(connection);
		}
		table(container);
		for (final var entry : expressions.entrySet()) {
			final var result = CheckConditionMigration.convertValue(entry.getKey(), columns(), source, target,
					List.of());
			assertNotNull(result.targetExpression(), result.toString());
			assertEquals(entry.getValue(), values(container, result.targetExpression()),
					entry.getKey() + " -> " + result.targetExpression() + " on " + target.getProductName());
		}
	}

	@Test
	void oracleNullFunctions() throws Exception {
		check(ORACLE, ORACLE_EXPRESSIONS, POSTGRES);
		check(ORACLE, ORACLE_EXPRESSIONS, MYSQL);
		check(ORACLE, ORACLE_EXPRESSIONS, SQL_SERVER_DB);
	}

	@Test
	void sqlServerNullFunctions() throws Exception {
		check(SQL_SERVER, SQL_SERVER_EXPRESSIONS, POSTGRES);
		check(SQL_SERVER, SQL_SERVER_EXPRESSIONS, MYSQL);
	}

	@Test
	void unresolvedNullFunctions() {
		final Dialect postgres = DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0, 0);
		// DECODE matches two NULLs; a column search value could be NULL.
		final var decode = CheckConditionMigration.convertValue("DECODE(a, b, 'same', 'different')", columns(), ORACLE,
				postgres, List.of());
		assertNull(decode.targetExpression());
		assertTrue(decode.unsupported().contains("matches even when both are NULL"), decode.toString());
		final var mixed = CheckConditionMigration.convertValue("COALESCE(a, 'none')", columns(), SQL_SERVER, postgres,
				List.of());
		assertNull(mixed.targetExpression());
		assertTrue(mixed.unsupported().contains("results of different types"), mixed.toString());
	}
}
