/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.metadata;

import java.sql.*;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Table;

/**
 * SHOW CREATE has no bulk equivalent; one query per relation preserves native
 * DDL.
 */
final class DatabricksDdl {
	private DatabricksDdl() {
	}

	static String read(Connection connection, Dialect dialect, Table table) {
		String name = dialect.getObjectFullName(table.getCatalogName(), table.getSchemaName(), table.getName());
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SHOW CREATE TABLE " + name)) {
			if (!rs.next())
				throw new SQLException("Missing SHOW CREATE result: " + name);
			String ddl = rs.getString(1);
			if (ddl == null || ddl.isBlank())
				throw new SQLException("Unavailable CREATE definition: " + name);
			if (rs.next())
				throw new SQLException("Multiple SHOW CREATE rows: " + name);
			return DatabricksViewReader.stripTerminator(ddl);
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read Databricks definition for " + name, e);
		}
	}
}
