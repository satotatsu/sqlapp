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
 * Resolves a diagnostic profile for typed tree traversal, where the root cursor
 * stays open while child SELECTs and writes run on the same transactional
 * connection via {@link com.sqlapp.jdbc.sql.JdbcTreeDataSession}. Reads only
 * {@link DatabaseMetaData} and driver properties; executes no SQL. MySQL
 * Connector/J without cursor fetch is refused, because it would hold the whole
 * root result in memory. Other drivers are not refused.
 */
final class TreeTraversalProfiles {

	/** A traversal profile with its driver details and notes. */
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
			final boolean remote = url.startsWith("jdbc:h2:tcp:") || url.startsWith("jdbc:h2:ssl:");
			return new Profile(remote ? "h2-server" : "h2-embedded", driverName, driverVersion,
					List.of("Root rows are processed in batches of the root batch size; child rows are loaded"
							+ " per root batch."));
		}
		if (lower.startsWith("hsql")) {
			final boolean remote = url.startsWith("jdbc:hsqldb:hsql:") || url.startsWith("jdbc:hsqldb:hsqls:")
					|| url.startsWith("jdbc:hsqldb:http:") || url.startsWith("jdbc:hsqldb:https:");
			return new Profile(remote ? "hsqldb-server" : "hsqldb-in-process", driverName, driverVersion,
					List.of("Root rows are processed in batches of the root batch size; child rows are loaded"
							+ " per root batch."));
		}
		if (lower.contains("postgresql")) {
			return new Profile("postgresql", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession on PostgreSQL."));
		}
		if (StreamingProfiles.isMySqlConnectorJ(lower)) {
			if (!Boolean.TRUE.equals(StreamingProfiles.mysqlCursorFetch(connection, url))) {
				throw new StreamingConfigurationException("Tree traversal with MySQL Connector/J requires"
						+ " useCursorFetch=true; otherwise the driver holds the full root result in memory."
						+ " Set it on the connection (URL or data source property)", null);
			}
			return new Profile("mysql", driverName, driverVersion, List
					.of("useCursorFetch=true: root rows are fetched in root-batch-size blocks from a server cursor."));
		}
		if (lower.contains("mariadb")) {
			return new Profile("mariadb", driverName, driverVersion,
					List.of("MariaDB Connector/J loads the remaining root rows into memory when a child read or write"
							+ " runs on the connection."));
		}
		if (lower.contains("mysql")) {
			return new Profile("mysql", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession."));
		}
		if (lower.contains("oracle")) {
			return new Profile("oracle", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession on Oracle."));
		}
		if (lower.contains("sql server") || lower.contains("mssql") || lower.contains("jtds")) {
			return new Profile("sqlserver", driverName, driverVersion,
					List.of("Root rows are fetched in root-batch-size blocks from a static server cursor, which keeps"
							+ " a copy of the root result in tempdb."));
		}
		if (lower.contains("db2") || url.startsWith("jdbc:db2:")) {
			return new Profile("db2", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession on Db2."));
		}
		if (lower.contains("sqlite") || url.startsWith("jdbc:sqlite:")) {
			return new Profile("sqlite", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession on SQLite."));
		}
		if (lower.contains("duckdb") || url.startsWith("jdbc:duckdb:")) {
			return new Profile("duckdb", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession on DuckDB."));
		}
		if (lower.contains("jaybird") || lower.contains("firebird") || url.startsWith("jdbc:firebirdsql:")) {
			return new Profile("firebird", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession on Firebird."));
		}
		if (lower.contains("informix") || url.startsWith("jdbc:informix-sqli:")) {
			return new Profile("informix", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession on Informix."));
		}
		if (lower.contains("hana") || url.startsWith("jdbc:sap:")) {
			return new Profile("saphana", driverName, driverVersion,
					List.of("Same-connection tree traversal via JdbcTreeDataSession on SAP HANA."));
		}
		return new Profile("jdbc-default", driverName, driverVersion,
				List.of("Same-connection tree traversal delegated to JdbcTreeDataSession."));
	}
}
