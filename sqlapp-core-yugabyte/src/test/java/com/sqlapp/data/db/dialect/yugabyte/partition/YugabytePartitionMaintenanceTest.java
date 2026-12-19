/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.yugabyte.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.yugabyte.Yugabyte11;
import com.sqlapp.data.db.dialect.yugabyte.Yugabyte15;
import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.PartitionOperation;

class YugabytePartitionMaintenanceTest {

	@Test
	void ysql11IsNotEnabled() {
		assertNull(new Yugabyte11().createPartitionDdlFactory());
		assertNull(new Yugabyte11().createPartitionInspector());
		assertNull(new Yugabyte11().createPartitionApplySupport());
	}

	@Test
	void ysql15IsEnabledWithoutAConcurrentDetach() {
		Yugabyte15 dialect = new Yugabyte15();
		Set<PartitionOperation> operations = dialect.createPartitionDdlFactory().supportedOperations();
		assertTrue(operations.contains(PartitionOperation.DETACH));
		assertTrue(operations.contains(PartitionOperation.ARCHIVE_TABLE));
		assertTrue(operations.contains(PartitionOperation.DROP_TABLE));
		assertTrue(operations.contains(PartitionOperation.CREATE_HASH));
		assertFalse(operations.contains(PartitionOperation.DETACH_CONCURRENTLY));
		// verified on 2025.2.0.0 and 2026.1.2.0 with table-level locks
		assertTrue(operations.contains(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS));
		assertNotNull(dialect.createPartitionInspector());
		assertInstanceOf(YugabytePartitionApplySupport.class, dialect.createPartitionApplySupport());
	}

	@Test
	void aTimedOutLockWaitIsALockTimeout() {
		YugabytePartitionApplySupport support = new YugabytePartitionApplySupport();
		assertEquals(FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("Timed out waiting for Acquire Advisory Lock", "XX000")));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("internal", "XX000")));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("lock", "55P03")));
	}

	@Test
	void appliesOnlyWithTransactionalDdl() throws SQLException {
		YugabytePartitionApplySupport support = new YugabytePartitionApplySupport();
		assertNull(support.applyProblem(setting("on")));
		String off = support.applyProblem(setting("off"));
		assertTrue(off.contains("yb_ddl_transaction_block_enabled") && off.contains("(it is off)"), off);
		String missing = support.applyProblem(setting(null));
		assertTrue(missing.contains("not available in this version"), missing);
	}

	@Test
	void expressionKeysAreNotSupportedUntilChecked() {
		assertThrows(PartitionKey.UnsupportedKeyException.class,
				() -> new YugabytePartitionApplySupport().resolveKey(null, "public", "events"));
	}

	@Test
	void theClusterIsIdentifiedByItsUniverse() {
		YugabytePartitionApplySupport support = new YugabytePartitionApplySupport();
		DatabaseIdentity identity = support
				.identify(answering(sql -> sql.contains("yb_servers()") ? "8e37aac4-4dee-4636-b29f-96534fb46ed5"
						: sql.contains("pg_control_system()") ? "7718453503974654159"
								: sql.contains("pg_database") ? "13665" : "yugabyte"));
		assertEquals(new DatabaseIdentity("yb-universe:8e37aac4-4dee-4636-b29f-96534fb46ed5", "13665", "yugabyte"),
				identity);
		// no single universe: the identity is incomplete and matches nothing
		DatabaseIdentity unknown = support.identify(answering(sql -> sql.contains("yb_servers()") ? null : "1"));
		assertNull(unknown.systemIdentifier());
		assertFalse(unknown.isSameAs(unknown));
	}

	/**
	 * A connection in auto-commit whose queries answer {@code answer} of the SQL.
	 */
	private static Connection answering(Function<String, String> answer) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getAutoCommit" -> true;
				case "prepareStatement" -> statement(answer.apply((String) args[0]));
				default -> null;
				});
	}

	private static PreparedStatement statement(String value) {
		ResultSet rs = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> switch (method.getName()) {
				case "next" -> true;
				case "getString" -> value;
				default -> null;
				});
		return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
				new Class<?>[] { PreparedStatement.class },
				(proxy, method, args) -> method.getName().equals("executeQuery") ? rs : null);
	}

	/** A connection whose {@code current_setting} answers {@code value}. */
	private static Connection setting(String value) {
		ResultSet rs = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> switch (method.getName()) {
				case "next" -> true;
				case "getString" -> value;
				default -> null;
				});
		PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
				PreparedStatement.class.getClassLoader(), new Class<?>[] { PreparedStatement.class },
				(proxy, method, args) -> method.getName().equals("executeQuery") ? rs : null);
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class },
				(proxy, method, args) -> method.getName().equals("prepareStatement") ? statement : null);
	}
}
