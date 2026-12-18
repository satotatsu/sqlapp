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

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

/**
 * Selects a verified same-connection profile for typed tree traversal, where
 * the root cursor stays open while child SELECTs and writes run on the same
 * transactional connection. Reads only {@link DatabaseMetaData}; executes no
 * SQL. Drivers without a verified profile are refused before any cursor opens.
 */
final class TreeTraversalProfiles {

	/** A verified traversal profile with its prerequisites and known limits. */
	record Profile(String mode, String driverName, String driverVersion, List<String> notes) {
		String describe() {
			return "Tree traversal profile " + mode + " (" + driverName + " " + driverVersion + "): "
					+ String.join(" ", notes);
		}
	}

	private TreeTraversalProfiles() {
	}

	static Profile resolve(final Connection connection) throws SQLException {
		final DatabaseMetaData metaData = connection.getMetaData();
		final String driverName = String.valueOf(metaData.getDriverName());
		final String driverVersion = String.valueOf(metaData.getDriverVersion());
		final String lower = driverName.toLowerCase(Locale.ROOT);
		final String url = String.valueOf(metaData.getURL()).toLowerCase(Locale.ROOT);
		if (lower.startsWith("h2")) {
			if (url.startsWith("jdbc:h2:tcp:") || url.startsWith("jdbc:h2:ssl:")) {
				throw unsupported("H2 is verified for typed tree traversal only in embedded mode; the connection"
						+ " uses the H2 server protocol (" + metaData.getURL() + ")");
			}
			return new Profile("h2-embedded", driverName, driverVersion,
					List.of("Embedded H2 keeps the root result in the database engine (spilling to disk above its"
							+ " MAX_MEMORY_ROWS setting) and allows child SELECTs and DML on the same connection"
							+ " while the root cursor is open.",
							"Root rows are processed in batches of the root batch size; child rows are loaded"
									+ " per root batch."));
		}
		if (lower.startsWith("hsql")) {
			if (url.startsWith("jdbc:hsqldb:hsql:") || url.startsWith("jdbc:hsqldb:hsqls:")
					|| url.startsWith("jdbc:hsqldb:http:") || url.startsWith("jdbc:hsqldb:https:")) {
				throw unsupported("HSQLDB is verified for typed tree traversal only in-process; the connection"
						+ " uses the HSQLDB server protocol (" + metaData.getURL() + ")");
			}
			return new Profile("hsqldb-in-process", driverName, driverVersion,
					List.of("In-process HSQLDB materializes the root result inside the engine (memory-bounded"
							+ " only by its result memory settings) and allows child SELECTs and DML on the same"
							+ " connection while the root cursor is open.",
							"Root rows are processed in batches of the root batch size; child rows are loaded"
									+ " per root batch."));
		}
		throw unsupported("Typed tree traversal (select/next) has no verified same-connection profile for "
				+ driverName + "; it is available for embedded H2 and in-process HSQLDB. Use the query API"
				+ " (sql(...).stream()) and the client write methods instead");
	}

	private static EntitySession.SessionFailure unsupported(final String message) {
		return new EntitySession.SessionFailure(WriteException.Reason.UNSUPPORTED, message, null);
	}
}
