/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;
import com.sqlapp.data.db.dialect.mysql.MySql;

/**
 * MySQL and MariaDB raise AUTO_INCREMENT past explicitly inserted keys by
 * themselves, so nothing needs to be synchronized.
 */
public class MySqlGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof MySql;
	}

	@Override
	public boolean followsInsertedKeys() {
		return true;
	}

	@Override
	public boolean hasGenerator(final Connection connection, final Dialect dialect, final Table table,
			final Column column) {
		return true;
	}

	@Override
	public BigInteger currentNext(final Connection connection, final Dialect dialect, final Table table,
			final Column column) {
		return null;
	}

	@Override
	public List<String> restart(final Connection connection, final Dialect dialect, final Table table,
			final Column column, final BigInteger next) {
		return List.of();
	}

	/**
	 * MariaDB 10.3+ sequences; MySQL has none. The capability follows the dialect's
	 * DEFAULT support for sequences.
	 */
	@Override
	public boolean supportsSequences(final Dialect dialect) {
		return dialect.getDefaultExpressionSupport().sequenceNextValue(null, "s") != null;
	}

	/**
	 * {@code next_not_cached_value} is an allocation boundary at or above the next
	 * value.
	 */
	@Override
	public BigInteger sequenceNext(final Connection connection, final Dialect dialect, final String schema,
			final String name) throws SQLException {
		try (var statement = connection.prepareStatement("SELECT 1 FROM information_schema.TABLES"
				+ " WHERE TABLE_SCHEMA = COALESCE(?, DATABASE()) AND TABLE_NAME = ? AND TABLE_TYPE = 'SEQUENCE'")) {
			statement.setString(1, schema);
			statement.setString(2, name);
			try (var rows = statement.executeQuery()) {
				if (!rows.next()) {
					return null;
				}
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement
						.executeQuery("SELECT next_not_cached_value FROM " + sequenceName(dialect, schema, name))) {
			return rows.next() ? rows.getBigDecimal(1).toBigIntegerExact() : null;
		}
	}

	@Override
	public List<String> restartSequence(final Connection connection, final Dialect dialect, final String schema,
			final String name, final BigInteger next) throws SQLException {
		final String sql = "ALTER SEQUENCE " + sequenceName(dialect, schema, name) + " RESTART WITH " + next;
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
		return List.of(sql);
	}

	private static String sequenceName(final Dialect dialect, final String schema, final String name) {
		return (schema == null ? "" : dialect.quoteIdentifier(schema) + ".") + dialect.quoteIdentifier(name);
	}
}
