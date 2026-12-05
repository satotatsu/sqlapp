/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.resolver;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.databricks.DialectHolder;
import com.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;

/** Does not identify arbitrary Apache Spark installations as Databricks. */
public class DatabricksDialectResolver extends ProductNameDialectResolver {
	public DatabricksDialectResolver() {
		super("Databricks(?: SQL)?", (major, minor, revision) -> com.sqlapp.data.db.dialect.databricks.Databricks
				.fromServerVersion(major + "." + minor, major >= 2000));
	}

	@Override
	public Dialect resolveDatabaseMetaData(DatabaseMetaData metadata) {
		try {
			if (matchesProductName(metadata.getDatabaseProductName()))
				return resolveVersion(metadata);
			String product = metadata.getDatabaseProductName();
			if (product == null || !(product.equalsIgnoreCase("Spark") || product.equalsIgnoreCase("Apache Spark")
					|| product.equalsIgnoreCase("SparkSQL")))
				return null;
			String driver = metadata.getDriverName();
			String url = metadata.getURL();
			if ((driver != null && driver.toLowerCase(java.util.Locale.ROOT).contains("databricks"))
					|| (url != null && url.regionMatches(true, 0, "jdbc:databricks:", 0, 16)))
				return resolveVersion(metadata);
			return null;
		} catch (SQLException e) {
			throw new IllegalStateException("Failed to identify Databricks JDBC connection", e);
		}
	}

	/**
	 * JDBC product versions can be driver/Spark versions; only current_version
	 * identifies DBR/SQL.
	 */
	private Dialect resolveVersion(DatabaseMetaData metadata) throws SQLException {
		var connection = metadata.getConnection();
		if (connection == null)
			return DialectHolder.defaultDialect;
		try (var st = connection.createStatement()) {
			st.setQueryTimeout(30);
			try (var rs = st.executeQuery("SELECT current_version().dbr_version, current_version().dbsql_version")) {
				if (!rs.next())
					throw new SQLException("Databricks current_version returned no row");
				String dbr = rs.getString(1), sql = rs.getString(2);
				if (dbr != null)
					return com.sqlapp.data.db.dialect.databricks.Databricks.fromServerVersion(dbr, false);
				if (sql != null)
					return com.sqlapp.data.db.dialect.databricks.Databricks.fromServerVersion(sql, true);
				return DialectHolder.defaultDialect;
			}
		} catch (SQLException e) {
			// current_version was introduced in 11.3. Only an unresolved routine is a
			// supported old-version fallback.
			if ("42883".equals(e.getSQLState()))
				return DialectHolder.defaultDialect;
			throw e;
		}
	}

}
