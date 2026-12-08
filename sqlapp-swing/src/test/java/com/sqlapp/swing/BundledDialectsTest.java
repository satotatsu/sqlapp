/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.sqlapp.data.db.dialect.DialectResolver;

class BundledDialectsTest {
	@ParameterizedTest
	@CsvSource({
		"HSQL Database Engine, 2, 7, hsql",
		"PostgreSQL, 16, 0, postgres",
		"MySQL, 8, 0, mysql",
		"Oracle, 19, 0, oracle",
		"Microsoft SQL Server, 16, 0, sqlserver",
		"SQLite, 3, 0, sqlite",
		"DuckDB, 1, 4, duckdb",
		"ClickHouse, 25, 0, clickhouse",
		"UCanAccess, 5, 0, mdb",
		"DB2, 11, 5, db2",
		"db2-zos, 13, 0, db2.zos",
		"db2-i, 7, 5, db2.i",
		"Dr.Sum, 5, 0, drsum",
		"Firebird, 5, 0, firebird",
		"H2, 2, 0, h2",
		"Informix, 14, 0, informix",
		"MariaDB, 11, 0, mariadb",
		"Aurora PostgreSQL, 16, 0, aurora.postgres",
		"Aurora MySQL, 8, 0, aurora.mysql",
		"EDB Postgres Advanced Server, 16, 0, edb.oracle",
		"AlloyDB, 16, 0, alloydb",
		"YugabyteDB, 15, 0, yugabyte",
		"CockroachDB, 24, 3, cockroach",
		"HDB, 2, 0, saphana",
		"Google Spanner, 1, 0, spanner",
		"Databricks, 1, 0, databricks",
		"ASE, 16, 0, sybase",
		"Vertica, 12, 0, vertica",
		"Phoenix, 5, 3, phoenix"
	})
	void resolvesBundledDialectWithoutConnecting(String product, int major, int minor, String dialectPackage) {
		var dialect = DialectResolver.getInstance().getDialect(product, major, minor, 0);
		assertEquals("com.sqlapp.data.db.dialect." + dialectPackage,
				dialect.getClass().getPackageName(), product);
	}
}
