/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.model;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.mysql.DialectHolder;
import com.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class MySqlMigrationModelExecutorTest {
	@Test
	void resolvesOnlyMySql8019AndLaterIncludingNumericTinyIntVariants() {
		for (var dialect : List.of(DialectHolder.mysql8019Dialect, DialectHolder.mysql840Dialect,
				DialectHolder.mysql900Dialect)) {
			assertInstanceOf(MySqlMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
			assertInstanceOf(MySqlMigrationModelExecutor.class, MigrationModelExecutorResolver
					.resolve(DialectHolder.getDialect(dialect, MySqlTinyInt1Mapping.NUMERIC)));
		}
		for (var dialect : List.of(DialectHolder.defaultDialect, DialectHolder.mysql570Dialect,
				DialectHolder.mysql800Dialect, DialectHolder.mysql801Dialect))
			assertTrue(MigrationModelExecutorResolver.find(dialect).isEmpty());
	}

	@Test
	void fixturesUseUnionAndUtf8HexWithoutBackslashModeDependencies() {
		var executor = MigrationModelExecutorResolver.resolve(DialectHolder.mysql840Dialect);
		assertFalse(executor.supportsTransactions());
		assertEquals("`select`", executor.identifier("select"));
		assertEquals("```select```", executor.identifier("`select`"));
		String fixture = executor.fixtureRelation(new Fixture(List.of("name"), List.of(List.of("日本語'\\")), null));
		assertTrue(fixture.contains("CONVERT(X'"));
		assertFalse(fixture.contains("日本語"));
		assertTrue(executor.fixtureRelation(new Fixture(List.of("name"), List.of(), null)).contains("WHERE 1=0"));
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("a".repeat(65)));
	}

	@Test
	void castBackTypesAreExplicitAndRejectUnmodeledTypes() {
		assertEquals("UNSIGNED", MySqlMigrationModelExecutor.castType("bigint unsigned"));
		assertEquals("SIGNED", MySqlMigrationModelExecutor.castType("tinyint(1)"));
		assertEquals("decimal(12,2)", MySqlMigrationModelExecutor.castType("decimal(12,2)"));
		assertEquals("datetime(6)", MySqlMigrationModelExecutor.castType("timestamp(6)"));
		assertEquals("CHAR CHARACTER SET utf8mb4", MySqlMigrationModelExecutor.castType("varchar(30)"));
		assertThrows(IllegalArgumentException.class, () -> MySqlMigrationModelExecutor.castType("json"));
	}
}
