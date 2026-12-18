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

import com.sqlapp.jdbc.sql.count.UnsupportedCountStructure;

/**
 * Thrown when a count cannot be derived or its result is invalid.
 * <p>
 * For an unsupported automatic conversion, {@link #getStructure()} names the
 * refused structure and the message explains how to supply an explicit count
 * query with {@code countSql} or {@code countSqlResource}. No count SQL has
 * been executed in that case.
 * </p>
 */
public class CountQueryException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	private final UnsupportedCountStructure structure;

	public CountQueryException(final String message, final String sourceIdentity,
			final UnsupportedCountStructure structure, final Throwable cause) {
		super(message, sourceIdentity, cause);
		this.structure = structure;
	}

	/**
	 * Refused structure for an unsupported conversion; null for an invalid count
	 * result.
	 */
	public UnsupportedCountStructure getStructure() {
		return structure;
	}
}
