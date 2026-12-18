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

import java.util.List;

/**
 * Thrown when a SQL template cannot be parsed or evaluated, for example when a
 * referenced parameter was not supplied.
 */
public class SqlTemplateException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	private final List<String> missingParameters;

	public SqlTemplateException(final String message, final String sourceIdentity, final Throwable cause) {
		super(message, sourceIdentity, cause);
		this.missingParameters = List.of();
	}

	public SqlTemplateException(final String message, final String sourceIdentity,
			final List<String> missingParameters) {
		super(message, sourceIdentity, null);
		this.missingParameters = List.copyOf(missingParameters);
	}

	/** Names of referenced parameters that were not supplied. */
	public List<String> getMissingParameters() {
		return missingParameters;
	}
}
