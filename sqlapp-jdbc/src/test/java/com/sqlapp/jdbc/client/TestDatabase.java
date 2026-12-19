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

import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import javax.sql.DataSource;

/**
 * In-memory databases and JDBC proxies for observing connection lifecycle.
 */
final class TestDatabase implements DataSource {

	final String url;
	final AtomicInteger opened = new AtomicInteger();
	final AtomicInteger closed = new AtomicInteger();
	final List<String> events = new ArrayList<>();
	final List<String> preparedSql = new ArrayList<>();
	/**
	 * Connection methods that throw an injected SQLException instead of running.
	 */
	final java.util.Set<String> failing = new java.util.HashSet<>();
	private final Connection keepAlive;

	private TestDatabase(final String url) throws SQLException {
		this.url = url;
		this.keepAlive = DriverManager.getConnection(url, "SA", "");
	}

	static TestDatabase h2() throws SQLException {
		return new TestDatabase("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
	}

	static TestDatabase hsql() throws SQLException {
		return new TestDatabase("jdbc:hsqldb:mem:" + UUID.randomUUID());
	}

	void execute(final String... statements) throws SQLException {
		try (Statement statement = keepAlive.createStatement()) {
			for (final String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	void shutdown() throws SQLException {
		try (Statement statement = keepAlive.createStatement()) {
			statement.execute("SHUTDOWN");
		} catch (final SQLException ignore) {
			// already closed
		}
		keepAlive.close();
	}

	Connection rawConnection() throws SQLException {
		return DriverManager.getConnection(url, "SA", "");
	}

	@Override
	public Connection getConnection() throws SQLException {
		final Connection connection = rawConnection();
		opened.incrementAndGet();
		final InvocationHandler handler = (proxy, method, args) -> {
			switch (method.getName()) {
			case "close" -> {
				closed.incrementAndGet();
				events.add("close");
			}
			case "setAutoCommit" -> events.add("setAutoCommit(" + args[0] + ")");
			case "rollback" -> events.add("rollback");
			case "commit" -> events.add("commit");
			case "abort" -> events.add("abort");
			case "prepareStatement" -> preparedSql.add((String) args[0]);
			default -> {
			}
			}
			if (failing.contains(method.getName())) {
				throw new SQLException("injected " + method.getName() + " failure");
			}
			try {
				return method.invoke(connection, args);
			} catch (final InvocationTargetException e) {
				throw e.getCause();
			}
		};
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, handler);
	}

	@Override
	public Connection getConnection(final String username, final String password) throws SQLException {
		return getConnection();
	}

	@Override
	public PrintWriter getLogWriter() {
		return null;
	}

	@Override
	public void setLogWriter(final PrintWriter out) {
	}

	@Override
	public void setLoginTimeout(final int seconds) {
	}

	@Override
	public int getLoginTimeout() {
		return 0;
	}

	@Override
	public Logger getParentLogger() {
		return Logger.getGlobal();
	}

	@Override
	public <T> T unwrap(final Class<T> iface) throws SQLException {
		throw new SQLException("not a wrapper");
	}

	@Override
	public boolean isWrapperFor(final Class<?> iface) {
		return false;
	}
}
