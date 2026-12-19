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
 * A Java schema declaration that cannot be compiled. Every problem that was
 * found is listed, not only the first one.
 */
public class SchemaDeclarationException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	private final List<String> errors;

	public SchemaDeclarationException(final List<String> errors) {
		super("Invalid Java schema declaration:" + System.lineSeparator() + "  "
				+ String.join(System.lineSeparator() + "  ", errors), (Throwable) null);
		this.errors = List.copyOf(errors);
	}

	public List<String> getErrors() {
		return errors;
	}
}
