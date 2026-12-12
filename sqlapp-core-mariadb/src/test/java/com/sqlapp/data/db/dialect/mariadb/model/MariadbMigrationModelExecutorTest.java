/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mariadb.model;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.mariadb.DialectHolder;
import com.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;
import com.sqlapp.jdbc.bulk.MigrationModelPublicationException;

class MariadbMigrationModelExecutorTest {
	@Test void resolvesMariaDb105AndLaterWithoutEnablingOlderOrOtherProducts() {
		for (var dialect : List.of(DialectHolder.mariadb10_50Dialect, DialectHolder.mariadb11_40Dialect,
				DialectHolder.mariadb11_50Dialect, DialectHolder.mariadb11_80Dialect, DialectHolder.mariadb12_10Dialect)) {
			assertInstanceOf(MariadbMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
			assertInstanceOf(MariadbMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(
					DialectHolder.getDialect(dialect, MySqlTinyInt1Mapping.NUMERIC)));
			assertFalse(new com.sqlapp.data.db.dialect.mysql.model.MySqlMigrationModelExecutorProvider().supports(dialect));
		}
		for (var dialect : List.of(DialectHolder.defaultDialect, DialectHolder.mariadb10_00Dialect,
				DialectHolder.mariadb10_20Dialect, DialectHolder.mariadb10_27Dialect, DialectHolder.mariadb10_30Dialect))
			assertTrue(MigrationModelExecutorResolver.find(dialect).isEmpty());
		assertFalse(new MariadbMigrationModelExecutorProvider().supports(com.sqlapp.data.db.dialect.mysql.DialectHolder.mysql840Dialect));
	}
	@Test void retainsMariaDbSpecificCollationCatalogAndFloatSemantics() {
		var executor = new MariadbMigrationModelExecutor(DialectHolder.mariadb10_50Dialect);
		assertFalse(executor.supportsTransactions());
		assertEquals("utf8mb4_nopad_bin", executor.outputCollation());
		assertEquals("sqlapp-mariadb", executor.ownershipNamespace());
		assertEquals("NULLIF(COLUMN_DEFAULT,'NULL')", executor.columnDefaultExpression());
		assertEquals("DOUBLE", executor.castBackType("float"));
		assertEquals("DOUBLE", executor.castBackType("float unsigned"));
		assertEquals("decimal(12,2)", executor.castBackType("decimal(12,2)"));
		assertEquals("`select`", executor.identifier("select"));
		assertThrows(IllegalArgumentException.class, () -> executor.validateSessionModes(Set.of("EMPTY_STRING_IS_NULL")));
		assertThrows(IllegalArgumentException.class, () -> executor.validateSessionModes(Set.of("ORACLE")));
	}
	@Test void reportsPublicationEvidenceWithoutLeakingDriverValues() {
		var executor = new MariadbMigrationModelExecutor(DialectHolder.mariadb11_40Dialect);
		var failure = executor.publicationFailure(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN,
				"`work`.`output`", new java.sql.SQLException("secret-row-value"));
		assertInstanceOf(MariadbModelPublicationException.class, failure);
		assertEquals(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
		assertTrue(executor.describeFailure(failure).contains("MariaDB"));
		assertFalse(executor.describeFailure(failure).contains("secret-row-value"));
	}
}
