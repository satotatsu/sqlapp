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
 * Evaluated SQL inspected without executing it. This is template evaluation
 * only; no server syntax or type validation is implied.
 *
 * @param sourceIdentity SQL source identity
 * @param dialect        dialect used for evaluation
 * @param sql            evaluated SQL with JDBC parameter markers
 * @param binds          ordered bind parameters
 * @param diagnostics    mapping and evaluation notes
 */
public record PreparedSql(String sourceIdentity, String dialect, String sql, List<PreparedBind> binds,
		List<String> diagnostics) {

	public PreparedSql {
		binds = List.copyOf(binds);
		diagnostics = List.copyOf(diagnostics);
	}
}
