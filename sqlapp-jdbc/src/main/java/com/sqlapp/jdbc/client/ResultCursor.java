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

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Spliterator;
import java.util.function.Consumer;

/**
 * Spliterator over an open result. Sequential only; release is idempotent.
 */
final class ResultCursor<T> implements Spliterator<T> {

	private final Resources resources;
	private final RowMapper<T> mapper;
	private final String sourceIdentity;
	private final StreamingProfile profile;
	private final Thread owner = Thread.currentThread();
	private final ExceptionTranslator translator;
	private int rowNumber;

	ResultCursor(final Resources resources, final RowMapper<T> mapper, final String sourceIdentity,
			final StreamingProfile profile, final ExceptionTranslator translator) {
		this.translator = translator;
		this.resources = resources;
		this.mapper = mapper;
		this.sourceIdentity = sourceIdentity;
		this.profile = profile;
	}

	StreamingProfile profile() {
		return profile;
	}

	@Override
	public boolean tryAdvance(final Consumer<? super T> action) {
		if (Thread.currentThread() != owner) {
			throw new IllegalStateException("A sqlapp-jdbc stream must be consumed on the thread that opened it");
		}
		if (resources.released) {
			return false;
		}
		final T value;
		try {
			if (!resources.resultSet.next()) {
				final Throwable failure = resources.release();
				if (failure != null) {
					throw translator.apply(SqlappJdbcClient.translate("Cannot release stream resources", failure, sourceIdentity));
				}
				return false;
			}
			value = mapper.mapRow(resources.resultSet, rowNumber++);
		} catch (final Throwable failure) {
			if (!resources.released) {
				resources.releaseAfter(failure);
			}
			throw translator.apply(SqlappJdbcClient.translate("Stream read failed", failure, sourceIdentity));
		}
		action.accept(value);
		return true;
	}

	/**
	 * Releases remaining resources. Idempotent. Throws when cleanup failed and no
	 * earlier failure was reported.
	 */
	void close() {
		final Throwable failure = resources.release();
		if (failure != null) {
			throw translator.apply(SqlappJdbcClient.translate("Cannot release stream resources", failure, sourceIdentity));
		}
	}

	@Override
	public Spliterator<T> trySplit() {
		return null;
	}

	@Override
	public long estimateSize() {
		return Long.MAX_VALUE;
	}

	@Override
	public int characteristics() {
		return ORDERED;
	}

	/**
	 * Resources of one stream, released in reverse order of acquisition.
	 */
	static final class Resources {
		private final ConnectionProvider.ConnectionLease lease;
		EvaluatedSql evaluated;
		PreparedStatement statement;
		ResultSet resultSet;
		private boolean ownedReadScope;
		private boolean restoreAutoCommit;
		boolean released;

		Resources(final ConnectionProvider.ConnectionLease lease) {
			this.lease = lease;
		}

		/**
		 * Starts a dedicated read scope with auto-commit disabled on an owned
		 * connection.
		 */
		void beginOwnedReadScope() throws SQLException {
			final Connection connection = lease.connection();
			if (connection.getAutoCommit()) {
				connection.setAutoCommit(false);
				restoreAutoCommit = true;
			}
			ownedReadScope = true;
		}

		/** Releases after a primary failure, attaching cleanup failures to it. */
		void releaseAfter(final Throwable primary) {
			final Throwable cleanup = release();
			if (cleanup != null && cleanup != primary) {
				primary.addSuppressed(cleanup);
			}
		}

		/**
		 * Releases everything once and returns the first cleanup failure with later
		 * ones suppressed, or null.
		 */
		Throwable release() {
			if (released) {
				return null;
			}
			released = true;
			Throwable failure = null;
			if (resultSet != null) {
				try {
					resultSet.close();
				} catch (final SQLException | RuntimeException e) {
					failure = add(failure, e);
				}
			}
			if (statement != null) {
				try {
					statement.close();
				} catch (final SQLException | RuntimeException e) {
					failure = add(failure, e);
				}
			}
			if (evaluated != null) {
				try {
					evaluated.close();
				} catch (final IOException | RuntimeException e) {
					failure = add(failure, e);
				}
			}
			boolean ended = true;
			if (ownedReadScope) {
				final Connection connection = lease.connection();
				try {
					// End the read-only scope; nothing written through this API is committed.
					connection.rollback();
				} catch (final SQLException | RuntimeException e) {
					failure = add(failure, e);
					ended = false;
				}
				if (restoreAutoCommit && ended) {
					try {
						connection.setAutoCommit(true);
					} catch (final SQLException | RuntimeException e) {
						failure = add(failure, e);
					}
				}
			}
			try {
				if (ended) {
					lease.release();
				} else {
					// Restoring auto-commit would commit whatever the scope left pending.
					lease.discard();
				}
			} catch (final SQLException | RuntimeException e) {
				failure = add(failure, e);
			}
			return failure;
		}

		private static Throwable add(final Throwable first, final Throwable next) {
			if (first == null) {
				return next;
			}
			first.addSuppressed(next);
			return first;
		}
	}
}
