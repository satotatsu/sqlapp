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
 * Driver retrieval mode requested for {@link SqlQuery#stream()}.
 */
public enum StreamingMode {
	/**
	 * Forward-only, read-only result with a positive fetch size and the documented
	 * prerequisites of the detected driver. Missing known prerequisites fail before
	 * execution.
	 */
	DEFAULT,
	/**
	 * MySQL Connector/J row-by-row streaming using the driver's
	 * {@code Integer.MIN_VALUE} fetch-size sentinel. No other statement may run on
	 * the connection until the stream is closed.
	 */
	MYSQL_ROW_BY_ROW;
}
