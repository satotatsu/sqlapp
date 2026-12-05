/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class SourceReadCommandTest {
	@Test
	void preservesTransactionsWhenSupportedAndReleasesBothKindsOfSource() {
		assertEquals(List.of("setAutoCommit", "read", "commit", "release"), read(true, false));
		assertEquals(List.of("read", "release"), read(false, false));
	}

	@Test
	void rollsBackOnlyTransactionalSourcesAndPropagatesReadFailures() {
		assertEquals(List.of("setAutoCommit", "read", "rollback", "release"), read(true, true));
		assertEquals(List.of("read", "release"), read(false, true));
	}

	private List<String> read(boolean transactional, boolean fail) {
		var calls = new ArrayList<String>();
		var metadata = (DatabaseMetaData) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> {
					if (method.getName().equals("supportsTransactions"))
						return transactional;
					throw new AssertionError(method.getName());
				});
		var connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("getMetaData"))
						return metadata;
					if (!transactional)
						throw new AssertionError("Nontransactional source: " + method.getName());
					calls.add(method.getName());
					return null;
				});
		var source = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
					if (method.getName().equals("getConnection"))
						return connection;
					throw new AssertionError(method.getName());
				});
		var command = new AbstractDataSourceCommand() {
			@Override
			protected void doRun() {
				executeSourceRead(source, current -> {
					assertSame(connection, current);
					calls.add("read");
					if (fail)
						throw new SQLException("read failed");
				});
			}
		};
		command.setCloseDataSource(false);
		command.setReleaseConnectionHandler((dataSource, current) -> {
			assertSame(source, dataSource);
			assertSame(connection, current);
			calls.add("release");
		});
		if (fail)
			assertThrows(RuntimeException.class, command::run);
		else
			command.run();
		return calls;
	}
}
