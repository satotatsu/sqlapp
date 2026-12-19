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

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

/**
 * Supplies connections to the client and states who owns their transaction.
 * <p>
 * Most applications use {@link SqlappJdbcClient#builder(DataSource)} or
 * {@link SqlappJdbcClient#builder(Connection)}. Integrations, such as a Spring
 * adapter, implement this interface to participate in an external connection
 * lifecycle.
 * </p>
 */
public interface ConnectionProvider {

	/**
	 * Acquires a connection for one operation or one open stream.
	 */
	ConnectionLease acquire() throws SQLException;

	/**
	 * Acquires a connection for one write operation. Integrations override this to
	 * refuse writes outside a required transaction; the default is
	 * {@link #acquire()}.
	 */
	default ConnectionLease acquireForWrite() throws SQLException {
		return acquire();
	}

	/**
	 * A connection held for one operation.
	 */
	interface ConnectionLease {

		/** The connection. */
		Connection connection();

		/**
		 * True when the client owns the connection and its transaction: it may change
		 * auto-commit for a read scope, must end that scope and must restore settings
		 * before {@link #release()}. False for a borrowed connection whose settings and
		 * transaction the client never changes.
		 */
		boolean ownsTransaction();

		/** Returns the connection to its owner; closes it for an owned lease. */
		void release() throws SQLException;

		/**
		 * Gives up an owned connection whose transaction end could not be confirmed,
		 * for example after a failed rollback or commit. Restoring auto-commit would
		 * commit pending work, so the connection is aborted
		 * ({@link Connection#abort(java.util.concurrent.Executor)}) instead, which also
		 * makes a pool evict it, and then released.
		 */
		default void discard() throws SQLException {
			SQLException failure = null;
			try {
				connection().abort(Runnable::run);
			} catch (final SQLException e) {
				failure = e;
			} catch (final RuntimeException | AbstractMethodError e) {
				failure = new SQLException("The driver cannot abort the connection: " + e, e);
			}
			try {
				release();
			} catch (final SQLException e) {
				if (failure == null) {
					failure = e;
				} else {
					failure.addSuppressed(e);
				}
			}
			if (failure != null) {
				throw failure;
			}
		}
	}

	/**
	 * Owned connections from a data source; each lease is a dedicated connection
	 * closed on release.
	 */
	static ConnectionProvider of(final DataSource dataSource) {
		java.util.Objects.requireNonNull(dataSource, "dataSource");
		return () -> {
			final Connection connection = dataSource.getConnection();
			return new ConnectionLease() {
				@Override
				public Connection connection() {
					return connection;
				}

				@Override
				public boolean ownsTransaction() {
					return true;
				}

				@Override
				public void release() throws SQLException {
					connection.close();
				}
			};
		};
	}

	/**
	 * A borrowed caller connection. The client never commits, rolls back, closes or
	 * changes its settings.
	 */
	static ConnectionProvider borrowed(final Connection connection) {
		java.util.Objects.requireNonNull(connection, "connection");
		final ConnectionLease lease = new ConnectionLease() {
			@Override
			public Connection connection() {
				return connection;
			}

			@Override
			public boolean ownsTransaction() {
				return false;
			}

			@Override
			public void release() {
				// The caller owns the connection.
			}

			@Override
			public void discard() {
				// The caller owns the connection and decides how to dispose of it.
			}
		};
		return () -> lease;
	}
}
