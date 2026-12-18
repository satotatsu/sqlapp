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
 * Unchecked failure raised by the sqlapp-jdbc client.
 * <p>
 * JDBC failures keep their {@link java.sql.SQLException} as the cause. The
 * message names the SQL source (inline text or resource path) when known.
 * </p>
 */
public class SqlappJdbcException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final String sourceIdentity;

	public SqlappJdbcException(final String message) {
		this(message, null, null);
	}

	public SqlappJdbcException(final String message, final Throwable cause) {
		this(message, null, cause);
	}

	public SqlappJdbcException(final String message, final String sourceIdentity, final Throwable cause) {
		super(sourceIdentity == null ? message : message + " [source=" + sourceIdentity + "]", cause);
		this.sourceIdentity = sourceIdentity;
	}

	/**
	 * The SQL source, such as {@code text} or {@code resource:employee/search.sql},
	 * or null when unknown.
	 */
	public String getSourceIdentity() {
		return sourceIdentity;
	}
}
