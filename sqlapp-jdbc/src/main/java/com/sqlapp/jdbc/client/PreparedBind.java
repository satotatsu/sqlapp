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
 * A bind parameter of evaluated SQL.
 *
 * @param ordinal  one-based JDBC parameter index
 * @param name     parameter expression from the template, or null
 * @param dataType resolved data type name, or null when inferred from the value
 * @param value    the value as text, or {@code <redacted>} unless values were
 *                 explicitly requested
 */
public record PreparedBind(int ordinal, String name, String dataType, String value) {

	/** Placeholder used for values that were not requested. */
	public static final String REDACTED = "<redacted>";
}
