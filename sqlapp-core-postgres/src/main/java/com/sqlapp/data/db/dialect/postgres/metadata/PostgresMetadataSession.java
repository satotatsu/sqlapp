package com.sqlapp.data.db.dialect.postgres.metadata;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Runs metadata reads with fixed session settings, and puts the previous values
 * back afterwards.
 * <p>
 * Catalog functions such as {@code pg_get_expr} write date and time values in
 * the session {@code DateStyle} and {@code TimeZone}. Fixing them makes the
 * text the same whatever the connection was set to. When a setting cannot be
 * fixed, the read does not run. When a setting cannot be put back, an exception
 * is thrown, so that a connection lent by the caller is not left changed
 * without notice.
 * </p>
 */
public final class PostgresMetadataSession {

	/** Settings used while partition bounds and other expressions are read. */
	public static final Map<String, String> EXPRESSION_SETTINGS;

	static {
		Map<String, String> settings = new LinkedHashMap<>();
		settings.put("DateStyle", "ISO, YMD");
		settings.put("TimeZone", "UTC");
		EXPRESSION_SETTINGS = java.util.Collections.unmodifiableMap(settings);
	}

	private PostgresMetadataSession() {
	}

	/**
	 * @param connection connection
	 * @param settings   settings to use, in order
	 * @param action     read to run
	 * @return result of the read
	 */
	public static <T> T with(Connection connection, Map<String, String> settings, Supplier<T> action) {
		Map<String, String> previous = new LinkedHashMap<>();
		try {
			for (Map.Entry<String, String> entry : settings.entrySet()) {
				String current = get(connection, entry.getKey());
				if (entry.getValue().equals(current)) {
					continue;
				}
				previous.put(entry.getKey(), current);
				String applied = set(connection, entry.getKey(), entry.getValue());
				if (!entry.getValue().equals(applied)) {
					throw new IllegalStateException(
							"PostgreSQL setting " + entry.getKey() + " is " + applied + ", not " + entry.getValue());
				}
			}
		} catch (SQLException | RuntimeException e) {
			RuntimeException failure = e instanceof RuntimeException r ? r
					: new IllegalStateException("PostgreSQL settings for reading metadata cannot be fixed", e);
			restore(connection, previous, failure);
			throw failure;
		}
		T result;
		try {
			result = action.get();
		} catch (RuntimeException e) {
			restore(connection, previous, e);
			throw e;
		}
		restore(connection, previous, null);
		return result;
	}

	private static void restore(Connection connection, Map<String, String> previous, RuntimeException failure) {
		RuntimeException restoreFailure = null;
		for (Map.Entry<String, String> entry : previous.entrySet()) {
			try {
				set(connection, entry.getKey(), entry.getValue());
			} catch (SQLException | RuntimeException e) {
				if (restoreFailure == null) {
					restoreFailure = new IllegalStateException(
							"PostgreSQL setting " + entry.getKey() + " cannot be put back to " + entry.getValue(), e);
				} else {
					restoreFailure.addSuppressed(e);
				}
			}
		}
		if (restoreFailure != null) {
			if (failure != null) {
				failure.addSuppressed(restoreFailure);
			} else {
				throw restoreFailure;
			}
		}
	}

	private static String get(Connection connection, String name) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT current_setting(?)")) {
			statement.setString(1, name);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					throw new SQLException("No value of setting " + name);
				}
				return rs.getString(1);
			}
		}
	}

	private static String set(Connection connection, String name, String value) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT set_config(?, ?, false)")) {
			statement.setString(1, name);
			statement.setString(2, value);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					throw new SQLException("No result of setting " + name);
				}
				return rs.getString(1);
			}
		}
	}
}
