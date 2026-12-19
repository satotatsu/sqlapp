/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.oracle.DialectHolder;
import com.sqlapp.jdbc.bulk.*;

class OracleMigrationModelExecutorTest {
	@Test
	void resolvesOnlySupportedOracleFamilyAndKeepsOldDialectSupportSeparate() {
		for (var dialect :
				List.of(
						DialectHolder.oracle12cDialect,
						DialectHolder.oracle19cDialect,
						DialectHolder.oracle23aiDialect,
						DialectHolder.oracle26aiDialect))
			assertInstanceOf(
					OracleMigrationModelExecutor.class,
					MigrationModelExecutorResolver.resolve(dialect));
		assertThrows(
				IllegalArgumentException.class,
				() -> MigrationModelExecutorResolver.resolve(DialectHolder.defaultDialect));
		assertFalse(
				new OracleMigrationModelExecutor(DialectHolder.oracle19cDialect)
						.supportsTransactions());
	}

	@Test
	void sharedQueryTokensKeepAlternativeQuotesAndIgnoreLiteralParameters() {
		String sql = "SELECT q'[don't ? DELETE]' AS x,nq'{?}' AS y,? AS z FROM DUAL";
		assertEquals(
				sql.replace("? AS z", "CAST(? AS NUMBER) AS z"),
				MigrationModelQuery.parameterCasts(sql, List.of("NUMBER")));
		assertEquals(
				sql.replace("? AS z", "CAST(NULL AS NUMBER) AS z"),
				MigrationModelQuery.metadataQuery(
						MigrationModelQuery.parameterCasts(sql, List.of("NUMBER"))));
		assertTrue(
				MigrationModelQuery.select(DialectHolder.oracle19cDialect, sql)
						.startsWith("SELECT"));
		assertThrows(
				IllegalArgumentException.class,
				() ->
						MigrationModelQuery.select(
								DialectHolder.oracle19cDialect,
								"SELECT 1 FROM DUAL DELETE FROM t"));
	}

	@Test
	void fixtureAndPredicateUseOracleSyntax() {
		var executor = new OracleMigrationModelExecutor(DialectHolder.oracle19cDialect);
		var fixture =
				com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture.rows(
						List.of("id", "name"), List.of(List.of(1, "O'Neil")));
		assertTrue(executor.fixtureRelation(fixture).contains("FROM DUAL"));
		assertTrue(executor.fixtureRelation(fixture).contains("N'O''Neil'"));
		assertEquals("CASE WHEN (x>0) THEN 0 ELSE 1 END=1", executor.predicateNotTrue("x>0"));
	}
}
