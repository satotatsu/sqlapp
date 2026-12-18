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

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;

/**
 * Selects the documented retrieval prerequisites for a driver without
 * executing SQL. Reads only {@link DatabaseMetaData} driver information and
 * driver-specific connection properties exposed through supported driver
 * facilities.
 */
final class StreamingProfiles {

	private StreamingProfiles() {
	}

	static StreamingProfile resolve(final Connection connection, final int fetchSize, final StreamingMode mode,
			final String sourceIdentity) throws SQLException {
		final DatabaseMetaData metaData = connection.getMetaData();
		final String driverName = String.valueOf(metaData.getDriverName());
		final String lower = driverName.toLowerCase(Locale.ROOT);
		final String url = String.valueOf(metaData.getURL());
		if (mode == StreamingMode.MYSQL_ROW_BY_ROW) {
			if (!isMySqlConnectorJ(lower)) {
				throw new StreamingConfigurationException(
						"StreamingMode.MYSQL_ROW_BY_ROW requires MySQL Connector/J; the driver is " + driverName,
						sourceIdentity);
			}
			return new StreamingProfile("mysql-row-by-row", driverName, Integer.MIN_VALUE, false, true,
					List.of("Connector/J streams rows one by one with the Integer.MIN_VALUE fetch-size sentinel.",
							"Finish or close the stream before any other statement on the same connection."));
		}
		if (lower.contains("postgresql")) {
			return new StreamingProfile("postgresql-cursor-fetch", driverName, fetchSize, true, true,
					List.of("pgJDBC uses cursor fetching only with auto-commit disabled, a forward-only result,"
							+ " a positive fetch size and a single statement.",
							"The transaction stays open until the stream is closed."));
		}
		if (lower.contains("oracle")) {
			return new StreamingProfile("oracle-forward-only-fetch", driverName, fetchSize, false, true,
					List.of("Oracle JDBC fetches forward-only results in fetch-size round trips."));
		}
		if (isMySqlConnectorJ(lower)) {
			final Boolean cursorFetch = mysqlCursorFetch(connection, url);
			if (!Boolean.TRUE.equals(cursorFetch)) {
				throw new StreamingConfigurationException("MySQL Connector/J buffers the full result by default."
						+ " Set useCursorFetch=true on the connection (URL or data source property), or select"
						+ " StreamingMode.MYSQL_ROW_BY_ROW for row-by-row streaming", sourceIdentity);
			}
			return new StreamingProfile("mysql-cursor-fetch", driverName, fetchSize, false, true,
					List.of("useCursorFetch=true: Connector/J uses server-side prepared statements and fetches"
							+ " fetch-size rows per round trip."));
		}
		if (lower.contains("sql server")) {
			if (url.toLowerCase(Locale.ROOT).contains("responsebuffering=full")) {
				throw new StreamingConfigurationException("The SQL Server connection uses responseBuffering=full,"
						+ " which buffers the full result; use adaptive response buffering", sourceIdentity);
			}
			return new StreamingProfile("sqlserver-adaptive-buffering", driverName, fetchSize, false, true,
					List.of("Adaptive response buffering is requested on the statement.",
							"Another statement on the same connection can buffer the remaining results.",
							"Closing early may read and discard remaining packets."));
		}
		if (lower.contains("h2") || lower.contains("hsql")) {
			return new StreamingProfile("embedded-forward-only", driverName, fetchSize, false, false,
					List.of("Rows are mapped lazily; bounded driver buffering is not certified for this engine."));
		}
		return new StreamingProfile("generic-forward-only", driverName, fetchSize, false, false,
				List.of("Rows are mapped lazily; driver buffering for this driver is unverified."));
	}

	/**
	 * Applies statement-level settings required by the profile.
	 */
	static void apply(final StreamingProfile profile, final Statement statement) throws SQLException {
		statement.setFetchSize(profile.fetchSize());
		if ("sqlserver-adaptive-buffering".equals(profile.mode())) {
			invokeIfPresent(statement, "com.microsoft.sqlserver.jdbc.ISQLServerStatement", "setResponseBuffering",
					"adaptive");
		}
	}

	private static boolean isMySqlConnectorJ(final String lowerDriverName) {
		return lowerDriverName.contains("mysql connector");
	}

	/**
	 * Reads Connector/J's useCursorFetch property through its connection
	 * property set when available, otherwise from the URL. Returns null when
	 * unknown.
	 */
	static Boolean mysqlCursorFetch(final Connection connection, final String url) {
		try {
			final Class<?> type = Class.forName("com.mysql.cj.jdbc.JdbcConnection", false,
					connection.getClass().getClassLoader());
			if (connection.isWrapperFor(type)) {
				final Object driverConnection = connection.unwrap(type);
				final Object propertySet = type.getMethod("getPropertySet").invoke(driverConnection);
				final Class<?> keyType = Class.forName("com.mysql.cj.conf.PropertyKey", false, type.getClassLoader());
				@SuppressWarnings({ "unchecked", "rawtypes" })
				final Object key = Enum.valueOf((Class) keyType, "useCursorFetch");
				final Object property = propertySet.getClass().getMethod("getBooleanProperty", keyType)
						.invoke(propertySet, key);
				final Object value = property.getClass().getMethod("getValue").invoke(property);
				if (value instanceof Boolean) {
					return (Boolean) value;
				}
			}
		} catch (final ReflectiveOperationException | SQLException | RuntimeException | LinkageError ignore) {
			// Fall back to the URL.
		}
		if (url != null && url.toLowerCase(Locale.ROOT).contains("usecursorfetch=true")) {
			return Boolean.TRUE;
		}
		return null;
	}

	private static void invokeIfPresent(final Statement statement, final String interfaceName,
			final String methodName, final String argument) throws SQLException {
		final Class<?> type;
		try {
			type = Class.forName(interfaceName, false, statement.getClass().getClassLoader());
		} catch (final ClassNotFoundException | LinkageError e) {
			return;
		}
		if (!statement.isWrapperFor(type)) {
			return;
		}
		try {
			final Method method = type.getMethod(methodName, String.class);
			method.invoke(statement.unwrap(type), argument);
		} catch (final ReflectiveOperationException e) {
			throw new SQLException("Cannot apply " + methodName + "(" + argument + ")", e);
		}
	}
}
