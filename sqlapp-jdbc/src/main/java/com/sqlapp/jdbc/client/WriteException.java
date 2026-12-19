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

/**
 * Failure of an object write. The result holds the entries executed before the
 * failure, the strategy and the transaction outcome: rolled back for an owned
 * transaction, pending for a caller- or Spring-managed one, which the caller
 * must roll back.
 */
public class WriteException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	/** Why the write failed. */
	public enum Reason {
		/** Invalid input detected before any DML, such as a null key. */
		INVALID_INPUT,
		/** A dialect, version or option combination that cannot run safely. */
		UNSUPPORTED,
		/** More than one row, or a count violating {@link WriteOptions#expectOne()}. */
		UNEXPECTED_COUNT,
		/** A JDBC failure, including a failed batch entry. */
		EXECUTION_FAILED,
		/** Generated values could not be read or written back. */
		GENERATED_VALUES,
		/**
		 * A session setting the client changed, SQL Server IDENTITY_INSERT, could not
		 * be restored. An owned connection was discarded; the owner of a borrowed
		 * connection must reset or discard it.
		 */
		SESSION_STATE,
		/** The transaction prerequisite of the connection is not met. */
		TRANSACTION_REQUIRED,
		/** Commit failed; the final transaction state is unknown. */
		COMMIT_FAILED,
		/**
		 * The write itself completed, but restoring or releasing the connection failed
		 * afterwards; the result keeps the transaction outcome.
		 */
		CLEANUP_FAILED
	}

	private final Reason reason;
	private final transient WriteResult<?> result;

	public WriteException(final String message, final Reason reason, final WriteResult<?> result,
			final Throwable cause) {
		super(message + (result != null ? " [" + result + "]" : ""), cause);
		this.reason = reason;
		this.result = result;
	}

	public Reason getReason() {
		return reason;
	}

	/** Partial result; null when the failure happened before planning. */
	public WriteResult<?> getResult() {
		return result;
	}
}
