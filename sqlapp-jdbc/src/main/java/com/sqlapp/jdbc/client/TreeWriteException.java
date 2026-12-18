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
 * Failure of a tree insert or entity session. The result keeps generated values
 * already written back, the tree execution evidence and the transaction
 * outcome. Values already assigned to mutable entities are not restored after
 * a rollback: discard or reconcile those entities before retrying.
 */
public class TreeWriteException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	private final WriteException.Reason reason;
	private final transient TreeWriteResult result;

	public TreeWriteException(final String message, final WriteException.Reason reason, final TreeWriteResult result,
			final Throwable cause) {
		super(message + (result != null ? " [" + result + "]" : ""), cause);
		this.reason = reason;
		this.result = result;
	}

	public WriteException.Reason getReason() {
		return reason;
	}

	/** Partial result; null when the failure happened before execution. */
	public TreeWriteResult getResult() {
		return result;
	}
}
