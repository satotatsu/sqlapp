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

import java.util.List;

/**
 * Result of a successful count conversion.
 *
 * @param sql         count SQL to execute; its parameter markers correspond one
 *                    to one, in order, to those of the source SQL
 * @param strategy    applied conversion strategy
 * @param syntax      dialect syntax used for the wrapper
 * @param diagnostics informational notes about the conversion
 */
public record CountSqlConversion(String sql, CountSqlStrategy strategy, CountSqlSyntax syntax,
		List<String> diagnostics) {

	public CountSqlConversion {
		diagnostics = List.copyOf(diagnostics);
	}
}
