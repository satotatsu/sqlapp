/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package com.sqlapp.data.db.dialect.mdb;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import io.github.spannm.jackcess.Database;
import net.ucanaccess.jdbc.UcanaccessConnection;

/**
 * Finds Access tables that UCanAccess did not load into its SQL mirror.
 * <p>
 * UCanAccess opens a file even when some tables cannot be loaded: tables it
 * cannot create (for example a linked table whose source is missing) and, since
 * UCanAccess 5.3.0, tables whose data it cannot read. Such tables are absent
 * from JDBC metadata and from SQL, so a migration that reads only the JDBC
 * catalog would silently miss them. The physical table list comes from Jackcess
 * and is compared with the JDBC catalog.
 * </p>
 */
public final class MdbUnresolvedTables {

	private MdbUnresolvedTables() {
	}

	/**
	 * Returns the Access tables missing from the UCanAccess SQL mirror, or an empty
	 * list for a connection that is not a UCanAccess connection.
	 */
	public static List<String> find(final Connection connection) throws SQLException {
		final UcanaccessConnection access = unwrap(connection);
		if (access == null) {
			return List.of();
		}
		return find(connection, access.getDbIO());
	}

	/**
	 * Returns the tables of {@code database} that the JDBC catalog of
	 * {@code connection} does not contain. System and temporary ({@code ~}) tables
	 * are excluded.
	 */
	public static List<String> find(final Connection connection, final Database database) throws SQLException {
		if (database == null) {
			return List.of();
		}
		final Set<String> loaded = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
		try (ResultSet rs = connection.getMetaData().getTables(null, null, "%", null)) {
			while (rs.next()) {
				loaded.add(rs.getString("TABLE_NAME"));
			}
		}
		final List<String> unresolved = new ArrayList<>();
		try {
			for (final String name : database.getTableNames()) {
				if (!name.startsWith("~") && !loaded.contains(name)) {
					unresolved.add(name);
				}
			}
		} catch (final IOException e) {
			throw new SQLException("Failed to list Access tables", e);
		}
		return List.copyOf(unresolved);
	}

	/**
	 * Opens the file through UCanAccess, with the mirror on disk, and returns the
	 * local (not linked) tables it did not load. The Access file is not modified.
	 */
	public static List<String> probe(final Path file) throws SQLException {
		final Path normalized = file.toAbsolutePath().normalize();
		try (Connection connection = DriverManager
				.getConnection("jdbc:ucanaccess://" + normalized + ";memory=false;immediatelyReleaseResources=true")) {
			final UcanaccessConnection access = unwrap(connection);
			final Database database = access.getDbIO();
			final List<String> local = new ArrayList<>();
			for (final String name : find(connection, database)) {
				try {
					final var metadata = database.getTableMetaData(name);
					if (metadata == null || !metadata.isLinked()) {
						local.add(name);
					}
				} catch (final IOException e) {
					local.add(name);
				}
			}
			return List.copyOf(local);
		}
	}

	private static UcanaccessConnection unwrap(final Connection connection) throws SQLException {
		// UCanAccess delegates Wrapper methods to HSQLDB, even for its own class.
		if (connection instanceof UcanaccessConnection direct) {
			return direct;
		}
		if (connection.isWrapperFor(UcanaccessConnection.class)) {
			return connection.unwrap(UcanaccessConnection.class);
		}
		return null;
	}
}
