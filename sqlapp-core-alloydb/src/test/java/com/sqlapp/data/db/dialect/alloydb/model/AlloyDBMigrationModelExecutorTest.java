/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.alloydb.model;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.alloydb.AlloyDB15;
import com.sqlapp.data.db.dialect.alloydb.AlloyDB17;
import com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutorProvider;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class AlloyDBMigrationModelExecutorTest {
	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
	}
	private Connection role(boolean jdbcReadOnly, Boolean recovery, String readOnly, List<String> queries, SQLException failure) {
		return proxy(Connection.class, (p,m,a) -> switch (m.getName()) {
			case "isReadOnly" -> jdbcReadOnly;
			case "createStatement" -> proxy(Statement.class, (s,sm,sa) -> switch (sm.getName()) {
				case "executeQuery" -> {
					queries.add(sa[0].toString());
					if (failure != null) throw failure;
					int[] position = {0};
					yield proxy(ResultSet.class, (r,rm,ra) -> switch (rm.getName()) {
						case "next" -> position[0]++ == 0;
						case "getBoolean" -> Boolean.TRUE.equals(recovery);
						case "wasNull" -> recovery == null;
						case "getString" -> readOnly;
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
	@Test void providerIsDistinctAndUsesOnlyTheDeclaredAlloyDBBaselines() {
		for (int major : List.of(15,16,17)) {
			var dialect = DialectResolver.getInstance().getDialect("alloydb-omni", major, 0, null);
			assertInstanceOf(AlloyDBMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
			assertFalse(new PostgresMigrationModelExecutorProvider().supports(dialect));
			var postgres = DialectResolver.getInstance().getDialect("PostgreSQL", major, 0, null);
			assertFalse(new AlloyDBMigrationModelExecutorProvider().supports(postgres));
		}
		assertFalse(new AlloyDBMigrationModelExecutorProvider().supports(DialectResolver.getInstance().getDialect("aurora-postgresql",17,0,null)));
		for (int major : List.of(14,18))
			assertThrows(IllegalArgumentException.class, () -> DialectResolver.getInstance().getDialect("alloydb-omni", major, 0, null));
	}
	@Test void writerProbeDoesNotChangeTransactionsAndOwnershipIsProductSpecific() throws Exception {
		var executor = new AlloyDBMigrationModelExecutor(new AlloyDB15());
		var queries = new ArrayList<String>();
		executor.validateExecutionConnection(role(false, false, "off", queries, null));
		assertEquals(List.of("SELECT pg_catalog.pg_is_in_recovery(), pg_catalog.current_setting('transaction_read_only')"), queries);
		assertTrue(executor.supportsTransactions());
		assertEquals("sqlapp-alloydb-transform:1", executor.managementMarkerPrefix());
	}
	@Test void rejectsReadersReadOnlyTransactionsAndUnknownStatus() {
		var executor = new AlloyDBMigrationModelExecutor(new AlloyDB17());
		var queries = new ArrayList<String>();
		assertThrows(IllegalArgumentException.class, () -> executor.validateExecutionConnection(role(true, false, "off", queries, null)));
		assertTrue(queries.isEmpty());
		assertThrows(IllegalArgumentException.class, () -> executor.validateExecutionConnection(role(false, true, "off", queries, null)));
		assertThrows(IllegalArgumentException.class, () -> executor.validateExecutionConnection(role(false, false, "on", queries, null)));
		assertThrows(SQLException.class, () -> executor.validateExecutionConnection(role(false, null, "off", queries, null)));
		assertThrows(SQLException.class, () -> executor.validateExecutionConnection(role(false, false, null, queries, null)));
		assertThrows(SQLException.class, () -> executor.validateExecutionConnection(role(false, false, "unknown", queries, null)));
		var failure = new SQLException("secret driver value", "42501");
		assertSame(failure, assertThrows(SQLException.class, () -> executor.validateExecutionConnection(role(false, false, "off", queries, failure))));
		assertFalse(executor.describeFailure(failure).contains("secret driver value"));
	}
	@Test void transactionEvidencePreservesAlloyDBIdentityAndNativeLookup() throws Exception {
		var connection = proxy(Connection.class, (p,m,a) -> switch (m.getName()) {
			case "getMetaData" -> proxy(DatabaseMetaData.class, (mp,mm,ma) -> mm.getName().equals("getDatabaseMajorVersion") ? 17 : null);
			case "createStatement" -> proxy(Statement.class, (sp,sm,sa) -> {
				if (sm.getName().equals("close")) return null;
				assertEquals("SELECT pg_current_xact_id()::text, current_setting('server_version')", sa[0]);
				return proxy(ResultSet.class, (rp,rm,ra) -> switch (rm.getName()) {
					case "next" -> true;
					case "getString" -> ra[0].equals(1) ? "1234" : "17.9";
					case "close" -> null;
					default -> throw new AssertionError(rm.getName());
				});
			});
			default -> throw new AssertionError(m.getName());
		});
		var evidence = new AlloyDBMigrationModelExecutor(new AlloyDB17()).transactionEvidence(connection);
		assertEquals("AlloyDB", evidence.product());
		assertEquals("xid8", evidence.transactionIdType());
		assertEquals("SELECT pg_xact_status('1234'::xid8)", evidence.statusQuery());
	}
}
