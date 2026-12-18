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

import com.sqlapp.jdbc.sql.count.CountSqlStrategy;

/**
 * Count SQL inspected without executing it.
 *
 * @param sourceIdentity     source of the count SQL (explicit count text or
 *                           resource, or the converted search query)
 * @param dialect            dialect used for evaluation and conversion
 * @param origin             whether the count SQL is explicit or converted
 * @param conversionStrategy conversion strategy; null for explicit count SQL
 * @param sql                count SQL
 * @param binds              ordered bind parameters
 * @param diagnostics        conversion notes
 */
public record PreparedCountSql(String sourceIdentity, String dialect, Origin origin,
		CountSqlStrategy conversionStrategy, String sql, List<PreparedBind> binds, List<String> diagnostics) {

	public PreparedCountSql {
		binds = List.copyOf(binds);
		diagnostics = List.copyOf(diagnostics);
	}

	/** Where the count SQL comes from. */
	public enum Origin {
		/** Supplied with {@code countSql(String)}. */
		EXPLICIT_TEXT,
		/** Supplied with {@code countSqlResource(String)}. */
		EXPLICIT_RESOURCE,
		/** Converted automatically from the search query. */
		AUTOMATIC;
	}
}
