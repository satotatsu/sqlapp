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
 * Retrieval strategy selected for a streaming query.
 *
 * @param mode                     strategy name, for example
 *                                 {@code postgresql-cursor-fetch}
 * @param driverName               JDBC driver name reported by the driver
 * @param fetchSize                driver fetch size or sentinel applied
 * @param requiresAutoCommitOff    whether cursor retrieval needs auto-commit
 *                                 disabled for the stream lifetime
 * @param boundedBufferingVerified whether bounded driver buffering is a
 *                                 documented property of this mode. False means
 *                                 Java-side mapping is lazy but driver
 *                                 buffering is not certified.
 * @param notes                    prerequisites and known limits
 */
public record StreamingProfile(String mode, String driverName, int fetchSize, boolean requiresAutoCommitOff,
		boolean boundedBufferingVerified, List<String> notes) {

	public StreamingProfile {
		notes = List.copyOf(notes);
	}
}
