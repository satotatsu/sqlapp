/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc-spring.
 *
 * sqlapp-jdbc-spring is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc-spring is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc-spring.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */


package com.sqlapp.jdbc.spring;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.sqlapp.jdbc.client.ConnectionProvider;
import com.sqlapp.jdbc.client.WriteException;

/**
 * Connections from Spring's connection lifecycle ({@link DataSourceUtils}).
 * <p>
 * Inside a Spring transaction (or transaction synchronization) the client
 * borrows the bound connection: it never commits, rolls back, closes or changes
 * settings, and write results stay pending until Spring ends the transaction.
 * Writes require an active read-write Spring transaction. Reads outside any
 * transaction get their own connection, released through Spring.
 * </p>
 */
public final class SpringConnectionProvider implements ConnectionProvider {

	private final DataSource dataSource;

	public SpringConnectionProvider(final DataSource dataSource) {
		this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
	}

	public DataSource getDataSource() {
		return dataSource;
	}

	@Override
	public ConnectionLease acquire() throws SQLException {
		final boolean participating = TransactionSynchronizationManager.isSynchronizationActive();
		final Connection connection = getConnection();
		final boolean owns = !participating && !DataSourceUtils.isConnectionTransactional(connection, dataSource);
		return lease(connection, owns);
	}

	@Override
	public ConnectionLease acquireForWrite() throws SQLException {
		if (!TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new WriteException("sqlapp-jdbc writes through Spring require an active transaction;"
					+ " run them in a @Transactional method or a TransactionTemplate",
					WriteException.Reason.TRANSACTION_REQUIRED, null, null);
		}
		if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
			throw new WriteException("The current Spring transaction is read-only",
					WriteException.Reason.TRANSACTION_REQUIRED, null, null);
		}
		final Connection connection = getConnection();
		if (!DataSourceUtils.isConnectionTransactional(connection, dataSource)) {
			DataSourceUtils.releaseConnection(connection, dataSource);
			throw new WriteException("The active Spring transaction does not manage this DataSource;"
					+ " use a transaction manager for the client's DataSource",
					WriteException.Reason.TRANSACTION_REQUIRED, null, null);
		}
		return lease(connection, false);
	}

	private Connection getConnection() throws SQLException {
		try {
			return DataSourceUtils.getConnection(dataSource);
		} catch (final org.springframework.jdbc.CannotGetJdbcConnectionException e) {
			if (e.getCause() instanceof SQLException sqlException) {
				throw sqlException;
			}
			throw e;
		}
	}

	private ConnectionLease lease(final Connection connection, final boolean owns) {
		return new ConnectionLease() {
			@Override
			public Connection connection() {
				return connection;
			}

			@Override
			public boolean ownsTransaction() {
				return owns;
			}

			@Override
			public void release() {
				DataSourceUtils.releaseConnection(connection, dataSource);
			}
		};
	}
}
