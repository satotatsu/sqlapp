/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.command;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;

import javax.sql.DataSource;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.converter.TimestampConverter;
import com.sqlapp.data.db.command.properties.CommitLogEnabledProperty;
import com.sqlapp.data.db.command.properties.DataSourceProperty;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.jdbc.ReleaseConnectionHandler;
import com.sqlapp.jdbc.function.ExceptionConsumer;
import com.sqlapp.jdbc.function.SQLConsumer;
import com.sqlapp.util.OutputTextBuilder;

public abstract class AbstractDataSourceCommand extends AbstractCommand
		implements DataSourceProperty, CommitLogEnabledProperty {

	private DataSource dataSource;

	private boolean closeDataSource = true;

	private final Converters outputTextBuilderConverters = newConverters();

	private ReleaseConnectionHandler releaseConnectionAndCloseDataSourceHandler = CommandDefaultUtils
			.getReleaseConnectionAndCloseDataSourceHandler();

	private ReleaseConnectionHandler releaseConnectionHandler = CommandDefaultUtils.getReleaseConnectionHandler();

	private SQLConsumer<Connection> commitHandler = CommandDefaultUtils.getCommitHandler();

	private SQLConsumer<Connection> lastCommitHandler = CommandDefaultUtils.getLastCommitHandler();

	private SQLConsumer<Connection> rollbackHandler = CommandDefaultUtils.getRollbackHandler();

	private boolean commitLogEnabled = false;

	protected Converters newConverters() {
		final Converters converters = new Converters();
		final TimestampConverter converter = converters.getConverter(Timestamp.class);
		converter.getZonedDateTimeConverter().setFormat("uuuu-MM-dd HH:mm:ss");
		return converters;
	}

	protected OutputTextBuilder createOutputTextBuilder() {
		final OutputTextBuilder builder = new OutputTextBuilder();
		builder.setConverters(outputTextBuilderConverters);
		return builder;
	}

	/**
	 * データソースからコネクションを取得して処理を行い、コネクションとデータソースのクローズを行います
	 * 
	 * @param dataSource DataSource
	 * @param cons       行う処理
	 */
	protected void execute(DataSource dataSource, ExceptionConsumer<Connection> cons) {
		if (this.isCloseDataSource()) {
			executeTranInternal(dataSource, cons, releaseConnectionAndCloseDataSourceHandler);
		} else {
			executeTranInternal(dataSource, cons, releaseConnectionHandler);
		}
	}

	/**
	 * データソースからコネクションを取得して処理を行い、コネクションとデータソースのクローズを行います
	 * 
	 * @param dataSource               DataSource
	 * @param cons                     行う処理
	 * @param releaseConnectionHandler ReleaseConnectionHandler
	 */
	private void executeTranInternal(DataSource dataSource, ExceptionConsumer<Connection> cons,
			ReleaseConnectionHandler releaseConnectionHandler) {
		Connection connection;
		try {
			connection = dataSource.getConnection();
		} catch (SQLException e) {
			logger.error(e.getMessage(), e);
			execute(() -> {
				if (this.releaseConnectionAndCloseDataSourceHandler != null) {
					this.releaseConnectionAndCloseDataSourceHandler.accept(dataSource, null);
				}
			});
			throw new RuntimeException(e);
		}
		try {
			connection.setAutoCommit(false);
			cons.accept(connection);
			commit(connection, lastCommitHandler);
		} catch (Exception e) {
			logger.error(e.getMessage(), e);
			try {
				rollback(connection);
			} catch (RuntimeException rollbackFailure) {
				if (e != rollbackFailure) {
					e.addSuppressed(rollbackFailure);
				}
			}
			getExceptionHandler().handle(e);
		} finally {
			execute(() -> {
				if (releaseConnectionHandler != null) {
					releaseConnectionHandler.accept(dataSource, connection);
				}
			});
		}
	}

	protected void executeNoTran(DataSource dataSource, ExceptionConsumer<Connection> cons) {
		executeInternal(dataSource, cons, releaseConnectionHandler);
	}

	/**
	 * Reads within a transaction when supported by the source. Nontransactional
	 * sources provide their native per-query consistency, without a snapshot
	 * promise.
	 */
	protected void executeSourceRead(DataSource dataSource, ExceptionConsumer<Connection> cons) {
		executeNoTranAndClose(dataSource, connection -> {
			if (!connection.getMetaData().supportsTransactions()) {
				cons.accept(connection);
				return;
			}
			connection.setAutoCommit(false);
			try {
				cons.accept(connection);
				commit(connection, lastCommitHandler);
			} catch (Exception failure) {
				try {
					rollback(connection);
				} catch (RuntimeException rollbackFailure) {
					if (failure != rollbackFailure)
						failure.addSuppressed(rollbackFailure);
				}
				throw failure;
			}
		});
	}

	/**
	 * Executes without an outer transaction while retaining the command's normal
	 * connection and data-source release policy.
	 */
	protected void executeNoTranAndClose(DataSource dataSource, ExceptionConsumer<Connection> cons) {
		if (this.isCloseDataSource()) {
			executeInternal(dataSource, cons, releaseConnectionAndCloseDataSourceHandler);
		} else {
			executeInternal(dataSource, cons, releaseConnectionHandler);
		}
	}

	/**
	 * データソースからコネクションを取得して処理を行い、コネクションとデータソースのクローズを行います
	 * 
	 * @param dataSource               DataSource
	 * @param cons                     行う処理
	 * @param releaseConnectionHandler ReleaseConnectionHandler
	 */
	private void executeInternal(DataSource dataSource, ExceptionConsumer<Connection> cons,
			ReleaseConnectionHandler releaseConnectionHandler) {
		Connection connection;
		try {
			connection = dataSource.getConnection();
		} catch (SQLException e) {
			logger.error(e.getMessage(), e);
			try {
				if (releaseConnectionHandler != null)
					releaseConnectionHandler.accept(dataSource, null);
			} catch (SQLException | RuntimeException cleanupFailure) {
				if (e != cleanupFailure)
					e.addSuppressed(cleanupFailure);
			}
			throw new RuntimeException(e);
		}
		try {
			cons.accept(connection);
		} catch (Exception e) {
			logger.error(e.getMessage(), e);
			getExceptionHandler().handle(e);
		} finally {
			execute(() -> {
				if (releaseConnectionHandler != null) {
					releaseConnectionHandler.accept(dataSource, connection);
				}
			});
		}
	}

	protected void commit(Connection connection) {
		commit(connection, commitHandler);
	}

	private void commit(Connection connection, SQLConsumer<Connection> commitHandler) {
		execute(() -> {
			if (commitHandler != null) {
				commitHandler.accept(connection);
				if (isCommitLogEnabled()) {
					this.info("commit");
				} else {
					this.debug("commit");
				}
			}
		});
	}

	protected void rollback(Connection connection) {
		execute(() -> {
			if (rollbackHandler != null) {
				rollbackHandler.accept(connection);
				this.info("rollback");
			}
		});
	}

	/**
	 * @return the dataSource
	 */
	public DataSource getDataSource() {
		return dataSource;
	}

	/**
	 * @param dataSource the dataSource to set
	 */
	public void setDataSource(final DataSource dataSource) {
		this.dataSource = dataSource;
	}

	/**
	 * @return the dialect
	 */
	public Dialect getDialect(Connection connection) {
		return DialectResolver.getInstance().getDialect(connection);
	}

	protected String getCurrentCatalogName(final Connection connection) throws SQLException {
		return getDialect(connection).getCatalogReader().getCurrentCatalogName(connection);
	}

	protected String getCurrentSchemaName(final Connection connection) throws SQLException {
		return getDialect(connection).getCatalogReader().getSchemaReader().getCurrentSchemaName(connection);
	}

	/**
	 * @param releaseConnectionAndCloseDataSourceHandler the
	 *                                                   releaseConnectionAndCloseDataSourceHandler
	 *                                                   to set
	 */
	public void setReleaseConnectionAndCloseDataSourceHandler(
			ReleaseConnectionHandler releaseConnectionAndCloseDataSourceHandler) {
		this.releaseConnectionAndCloseDataSourceHandler = releaseConnectionAndCloseDataSourceHandler;
	}

	/**
	 * @return the handler that releases a connection and closes the DataSource
	 */
	protected ReleaseConnectionHandler getReleaseConnectionAndCloseDataSourceHandler() {
		return releaseConnectionAndCloseDataSourceHandler;
	}

	/**
	 * @return the handler that releases a connection
	 */
	protected ReleaseConnectionHandler getReleaseConnectionHandler() {
		return releaseConnectionHandler;
	}

	/**
	 * @param releaseConnectionHandler the releaseConnectionHandler to set
	 */
	public void setReleaseConnectionHandler(ReleaseConnectionHandler releaseConnectionHandler) {
		this.releaseConnectionHandler = releaseConnectionHandler;
	}

	/**
	 * @param commitHandler the commitHandler to set
	 */
	public void setCommitHandler(SQLConsumer<Connection> commitHandler) {
		this.commitHandler = commitHandler;
	}

	/**
	 * @param lastCommitHandler the commitHandler to set
	 */
	public void setLastCommitHandler(SQLConsumer<Connection> lastCommitHandler) {
		this.lastCommitHandler = lastCommitHandler;
	}

	/**
	 * @param rollbackHandler the rollbackHandler to set
	 */
	public void setRollbackHandler(SQLConsumer<Connection> rollbackHandler) {
		this.rollbackHandler = rollbackHandler;
	}

	/**
	 * @return the closeDataSource
	 */
	public boolean isCloseDataSource() {
		return closeDataSource;
	}

	/**
	 * @param closeDataSource the closeDataSource to set
	 */
	public void setCloseDataSource(boolean closeDataSource) {
		this.closeDataSource = closeDataSource;
	}

	public boolean isCommitLogEnabled() {
		return commitLogEnabled;
	}

	public void setCommitLogEnabled(boolean commitLogEnabled) {
		this.commitLogEnabled = commitLogEnabled;
	}

}
