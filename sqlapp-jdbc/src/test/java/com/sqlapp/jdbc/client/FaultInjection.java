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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

/**
 * Wraps a real connection, overriding metadata and injecting failures into
 * selected JDBC methods.
 */
final class FaultInjection {

	private FaultInjection() {
	}

	/**
	 * @param driverName  driver name reported by metadata, or null for the real one
	 * @param url         URL reported by metadata, or null for the real one
	 * @param failMethods "Type.method" names that throw SQLException, for example
	 *                    "ResultSet.close" or "PreparedStatement.executeQuery"
	 */
	static Connection wrap(final Connection connection, final String driverName, final String url,
			final Set<String> failMethods) {
		return proxy(Connection.class, connection,
				Map.of("getDriverName", driverName == null ? "" : driverName, "getURL", url == null ? "" : url),
				failMethods);
	}

	@SuppressWarnings("unchecked")
	private static <T> T proxy(final Class<T> type, final Object target, final Map<String, String> metadata,
			final Set<String> failMethods) {
		final InvocationHandler handler = (proxy, method, args) -> {
			if (failMethods.contains(type.getSimpleName() + "." + method.getName())) {
				throw new SQLException("injected " + type.getSimpleName() + "." + method.getName() + " failure");
			}
			if (type == DatabaseMetaData.class && metadata.containsKey(method.getName())
					&& !metadata.get(method.getName()).isEmpty()) {
				return metadata.get(method.getName());
			}
			final Object result;
			try {
				result = method.invoke(target, args);
			} catch (final InvocationTargetException e) {
				throw e.getCause();
			}
			if (result instanceof DatabaseMetaData && type != DatabaseMetaData.class) {
				return proxy(DatabaseMetaData.class, result, metadata, failMethods);
			}
			if (result instanceof PreparedStatement && type == Connection.class) {
				return proxy(PreparedStatement.class, result, metadata, failMethods);
			}
			if (result instanceof ResultSet && type == PreparedStatement.class) {
				return proxy(ResultSet.class, result, metadata, failMethods);
			}
			return result;
		};
		return (T) Proxy.newProxyInstance(FaultInjection.class.getClassLoader(), new Class<?>[] { type }, handler);
	}
}
