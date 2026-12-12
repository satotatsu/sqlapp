/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.model;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PostgresModelConnectionsTest {
	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
	}

	@ParameterizedTest
	@ValueSource(strings = { "Aurora PostgreSQL", "AlloyDB" })
	void unknownStatusAndQueryFailuresCloseResourcesWithoutMutatingTransactions(String product) {
		for (boolean queryFails : List.of(false, true)) {
			var closed = new ArrayList<String>();
			var denied = new SQLException("secret driver details", "42501");
			var connection = proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
			case "isReadOnly" -> false;
			case "createStatement" -> proxy(Statement.class, (s, sm, sa) -> switch (sm.getName()) {
			case "executeQuery" -> {
				if (queryFails)
					throw denied;
				yield proxy(ResultSet.class, (r, rm, ra) -> switch (rm.getName()) {
				case "next" -> false;
				case "close" -> {
					closed.add("rows");
					yield null;
				}
				default -> throw new AssertionError(rm.getName());
				});
			}
			case "close" -> {
				closed.add("statement");
				yield null;
			}
			default -> throw new AssertionError(sm.getName());
			});
			default -> throw new AssertionError("Connection must not be mutated: " + m.getName());
			});
			var failure = assertThrows(SQLException.class,
					() -> PostgresModelConnections.requireWriter(connection, product));
			if (queryFails)
				assertSame(denied, failure);
			else
				assertTrue(failure.getMessage().contains(product));
			assertEquals(queryFails ? List.of("statement") : List.of("rows", "statement"), closed);
		}
	}
}
