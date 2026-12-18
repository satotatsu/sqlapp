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
 * Thrown when a cardinality-limited read returns an unexpected number of rows.
 */
public class IncorrectResultSizeException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	private final String expected;

	private final long actualAtLeast;

	public IncorrectResultSizeException(final String expected, final long actualAtLeast,
			final String sourceIdentity) {
		super("Expected " + expected + " row(s) but the query returned " + (actualAtLeast > 1 ? "at least " : "")
				+ actualAtLeast, sourceIdentity, null);
		this.expected = expected;
		this.actualAtLeast = actualAtLeast;
	}

	/** Expected cardinality, for example {@code exactly 1} or {@code 0 or 1}. */
	public String getExpected() {
		return expected;
	}

	/**
	 * Number of rows read before the check failed. Reading stops at the first
	 * excess row, so the actual result may be larger.
	 */
	public long getActualAtLeast() {
		return actualAtLeast;
	}
}
