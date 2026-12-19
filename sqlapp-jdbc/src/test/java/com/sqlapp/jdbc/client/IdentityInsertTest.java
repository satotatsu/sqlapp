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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.h2.tools.SimpleResultSet;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.jdbc.client.WriteEntities.Employee;

/**
 * Scoped SQL Server IDENTITY_INSERT handling on a recording JDBC connection; no
 * external database is contacted.
 */
class IdentityInsertTest {

	/** Executed statements, transaction calls and close/abort, in order. */
	private final List<String> events = new ArrayList<>();
	private Predicate<String> failing = sql -> false;
	private boolean autoCommit = true;

	private SqlappJdbcClient client(final boolean owned) {
		final Connection connection = connection();
		final ConnectionProvider provider = owned ? () -> new ConnectionProvider.ConnectionLease() {
			@Override
			public Connection connection() {
				return connection;
			}

			@Override
			public boolean ownsTransaction() {
				return true;
			}

			@Override
			public void release() {
				events.add("release");
			}
		} : ConnectionProvider.borrowed(connection);
		return SqlappJdbcClient.builder(provider)
				.dialect(DialectResolver.getInstance().getDialect("Microsoft SQL Server", 16, 0))
				.schema(WriteFixture.employee()).register(Employee.class).build();
	}

	@SuppressWarnings("unchecked")
	private static <T> T proxy(final Class<T> type, final InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
	}

	private void run(final String sql) throws SQLException {
		events.add(sql);
		if (failing.test(sql)) {
			throw new SQLException("injected: " + sql);
		}
	}

	private Connection connection() {
		return proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
		case "getAutoCommit" -> autoCommit;
		case "setAutoCommit" -> {
			autoCommit = (Boolean) args[0];
			yield null;
		}
		case "commit", "rollback", "abort" -> {
			events.add(method.getName());
			yield null;
		}
		case "createStatement" -> proxy(Statement.class, (s, m, a) -> {
			if (m.getName().equals("execute")) {
				run((String) a[0]);
				return false;
			}
			return null;
		});
		case "prepareStatement" ->
			statement(((String) args[0]).matches("(?s).*\\bid\\b.*") ? "INSERT explicit" : "INSERT generated");
		default -> null;
		});
	}

	private PreparedStatement statement(final String name) {
		final int[] size = { 0 };
		return proxy(PreparedStatement.class, (s, m, a) -> switch (m.getName()) {
		case "addBatch" -> {
			size[0]++;
			yield null;
		}
		case "executeBatch" -> {
			run(name);
			final int[] counts = new int[size[0]];
			java.util.Arrays.fill(counts, 1);
			size[0] = 0;
			yield counts;
		}
		case "executeUpdate" -> {
			run(name);
			yield 1;
		}
		case "getGeneratedKeys" -> {
			final SimpleResultSet keys = new SimpleResultSet();
			keys.addColumn("GENERATED_KEYS", Types.BIGINT, 19, 0);
			keys.addRow(77L);
			yield keys;
		}
		default -> null;
		});
	}

	private static Employee employee(final Long id) {
		return new Employee(id, "E" + id, "name", 1, "note");
	}

	private static final WriteOptions PRESERVE = WriteOptions.defaults().preserveGeneratedValues();
	private static final String ON = "SET IDENTITY_INSERT employee ON";
	private static final String OFF = "SET IDENTITY_INSERT employee OFF";

	@Test
	void settingIsScopedToTheExplicitInsert() {
		final WriteResult<Employee> result = client(true).batchInsert(List.of(employee(5L), employee(6L)), PRESERVE);
		assertEquals(List.of(ON, "INSERT explicit", OFF, "commit", "release"), events);
		assertTrue(result.getDiagnostics().stream().anyMatch(d -> d.contains("IDENTITY_INSERT is ON")),
				result.getDiagnostics().toString());
	}

	@Test
	void mixedInputsSwitchTheSettingInInputOrder() {
		final Employee generated = employee(null);
		client(true).batchInsert(List.of(employee(5L), generated, employee(6L)), PRESERVE);
		assertEquals(List.of(ON, "INSERT explicit", OFF, "INSERT generated", ON, "INSERT explicit", OFF, "commit",
				"release"), events);
		assertEquals(77L, generated.getId());
	}

	@Test
	void generatedInsertNeverTouchesTheSetting() {
		client(true).insert(employee(null), PRESERVE);
		assertEquals(List.of("INSERT generated", "commit", "release"), events);
	}

	@Test
	void mergeOnAnIdentityKeyUsesTheSetting() {
		client(true).merge(employee(5L));
		assertEquals(3, events.indexOf("commit"), events.toString());
		assertEquals(ON, events.get(0));
		assertEquals(OFF, events.get(2));
	}

	@Test
	void failedInsertStillTurnsTheSettingOff() {
		failing = sql -> sql.startsWith("INSERT");
		final WriteException e = assertThrows(WriteException.class, () -> client(true).insert(employee(5L), PRESERVE));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason());
		assertEquals(List.of(ON, "INSERT explicit", OFF, "rollback", "release"), events);
		assertTrue(autoCommit);
	}

	@Test
	void unrestoredSettingRollsBackAndDiscardsAnOwnedConnection() {
		failing = OFF::equals;
		final WriteException e = assertThrows(WriteException.class, () -> client(true).insert(employee(5L), PRESERVE));
		assertEquals(WriteException.Reason.SESSION_STATE, e.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertEquals(List.of(ON, "INSERT explicit", OFF, "rollback", "abort", "release"), events);
	}

	@Test
	void insertAndRestoreFailuresAreBothReported() {
		failing = sql -> sql.startsWith("INSERT") || sql.equals(OFF);
		final WriteException e = assertThrows(WriteException.class, () -> client(true).insert(employee(5L), PRESERVE));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason());
		assertTrue(e.getSuppressed()[0].getMessage().contains(OFF), e.toString());
		assertTrue(events.contains("abort"), events.toString());
	}

	@Test
	void borrowedConnectionNeedsADeclaredSessionState() {
		autoCommit = false;
		final WriteException e = assertThrows(WriteException.class, () -> client(false).insert(employee(5L), PRESERVE));
		assertEquals(WriteException.Reason.UNSUPPORTED, e.getReason());
		assertTrue(e.getMessage().contains("identityInsertInitiallyOff"), e.getMessage());
		assertTrue(events.isEmpty(), events.toString());

		client(false).insert(employee(5L), PRESERVE.identityInsertInitiallyOff());
		assertEquals(List.of(ON, "INSERT explicit", OFF), events);
		assertFalse(autoCommit);
	}

	@Test
	void borrowedConnectionReportsAnUnrestoredSetting() {
		autoCommit = false;
		failing = OFF::equals;
		final WriteException e = assertThrows(WriteException.class,
				() -> client(false).insert(employee(5L), PRESERVE.identityInsertInitiallyOff()));
		assertEquals(WriteException.Reason.SESSION_STATE, e.getReason());
		assertEquals(TransactionOutcome.PENDING, e.getResult().getTransactionOutcome());
		assertTrue(e.getResult().getDiagnostics().stream().anyMatch(d -> d.contains("reset or discard")),
				e.getResult().getDiagnostics().toString());
		assertFalse(events.contains("abort"), events.toString());
	}
}
