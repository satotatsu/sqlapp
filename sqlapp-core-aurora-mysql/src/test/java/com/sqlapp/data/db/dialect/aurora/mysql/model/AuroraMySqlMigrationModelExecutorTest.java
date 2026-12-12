/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.aurora.mysql.model;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.List;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql80;
import com.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql84;
import com.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;
import com.sqlapp.jdbc.bulk.MigrationModelPublicationException;

class AuroraMySqlMigrationModelExecutorTest {
	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
	}
	private Connection connection(boolean jdbcReadOnly, Integer engineReadOnly, List<String> calls, SQLException failure) {
		return proxy(Connection.class, (p,m,a) -> switch (m.getName()) {
		case "isReadOnly" -> jdbcReadOnly;
		case "createStatement" -> proxy(Statement.class, (s,sm,sa) -> switch (sm.getName()) {
			case "executeQuery" -> {
				calls.add(sa[0].toString());
				if (failure != null) throw failure;
				int[] rows = {0};
				yield proxy(ResultSet.class, (r,rm,ra) -> switch (rm.getName()) {
					case "next" -> rows[0]++ == 0;
					case "getInt" -> engineReadOnly == null ? 0 : engineReadOnly;
					case "wasNull" -> engineReadOnly == null;
					case "close" -> null;
					default -> throw new AssertionError(rm.getName());
				});
			}
			case "close" -> null;
			default -> throw new AssertionError(sm.getName());
		});
		default -> throw new AssertionError("Unexpected connection operation: " + m.getName());
		});
	}
	@Test void resolvesOnlySupportedAuroraIdentitiesIncludingNumericTinyInt() {
		for (var mapping : MySqlTinyInt1Mapping.values()) for (var dialect : List.of(new AuroraMySql80(mapping), new AuroraMySql84(mapping))) {
			assertInstanceOf(AuroraMySqlMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
			assertFalse(new com.sqlapp.data.db.dialect.mysql.model.MySqlMigrationModelExecutorProvider().supports(dialect));
		}
		var provider = new AuroraMySqlMigrationModelExecutorProvider();
		assertFalse(provider.supports(com.sqlapp.data.db.dialect.mysql.DialectHolder.mysql8019Dialect));
		assertFalse(provider.supports(com.sqlapp.data.db.dialect.mysql.DialectHolder.mysql840Dialect));
	}
	@Test void writerCheckIsReadOnlyAndDoesNotMutateTheConnection() throws SQLException {
		var calls = new ArrayList<String>();
		var executor = new AuroraMySqlMigrationModelExecutor(new AuroraMySql80());
		executor.validatePublicationConnection(connection(false, 0, calls, null));
		assertEquals(List.of("SELECT @@global.innodb_read_only"), calls);
		assertFalse(executor.supportsTransactions());
		assertEquals("utf8mb4_0900_bin", executor.outputCollation());
		assertEquals("sqlapp-aurora-mysql", executor.ownershipNamespace());
	}
	@Test void rejectsJdbcAndEngineReadersWithoutGuessingWriterStatus() {
		var executor = new AuroraMySqlMigrationModelExecutor(new AuroraMySql84());
		var calls = new ArrayList<String>();
		assertThrows(IllegalArgumentException.class, () -> executor.validatePublicationConnection(connection(true, 0, calls, null)));
		assertTrue(calls.isEmpty());
		assertThrows(IllegalArgumentException.class, () -> executor.validatePublicationConnection(connection(false, 1, calls, null)));
		assertThrows(SQLException.class, () -> executor.validatePublicationConnection(connection(false, null, calls, null)));
		assertThrows(SQLException.class, () -> executor.validatePublicationConnection(connection(false, 2, calls, null)));
		var denied = new SQLException("secret driver row", "42000", 1227);
		assertSame(denied, assertThrows(SQLException.class, () -> executor.validatePublicationConnection(connection(false, 0, calls, denied))));
		assertFalse(executor.describeFailure(denied).contains("secret driver row"));
	}
	@Test void publicationEvidenceKeepsAuroraIdentityAndSafeCommonOutcomes() {
		var executor = new AuroraMySqlMigrationModelExecutor(new AuroraMySql84());
		var failure = executor.publicationFailure(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN,
				"`work`.`output`", new SQLException("secret driver row"));
		assertInstanceOf(AuroraMySqlModelPublicationException.class, failure);
		assertEquals(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
		assertTrue(executor.describeFailure(failure).contains("Aurora MySQL"));
		assertFalse(executor.describeFailure(failure).contains("secret driver row"));
	}
}
