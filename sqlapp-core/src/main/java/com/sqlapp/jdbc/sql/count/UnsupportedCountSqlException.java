/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.sql.count;

/**
 * Thrown when an evaluated query cannot be converted into a count query
 * without risking a change of its cardinality. Use an explicit count query
 * instead.
 */
public class UnsupportedCountSqlException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final UnsupportedCountStructure structure;

	private final String detail;

	public UnsupportedCountSqlException(final UnsupportedCountStructure structure, final String detail) {
		super(createMessage(structure, detail));
		this.structure = structure;
		this.detail = detail;
	}

	private static String createMessage(final UnsupportedCountStructure structure, final String detail) {
		final StringBuilder builder = new StringBuilder("Automatic count conversion is not supported: ");
		builder.append(structure.getDescription());
		if (detail != null && !detail.isEmpty()) {
			builder.append(" (").append(detail).append(')');
		}
		builder.append(". Supply an explicit count query instead.");
		return builder.toString();
	}

	/** The refused structure. */
	public UnsupportedCountStructure getStructure() {
		return structure;
	}

	/** Additional detail such as the offending keyword, or null. */
	public String getDetail() {
		return detail;
	}
}
