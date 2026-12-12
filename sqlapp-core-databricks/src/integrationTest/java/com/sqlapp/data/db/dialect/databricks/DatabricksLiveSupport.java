package com.sqlapp.data.db.dialect.databricks;

import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.Schema;

final class DatabricksLiveSupport {
	private DatabricksLiveSupport() {
	}

	@FunctionalInterface
	interface Scenario {
		void run(Connection connection, Databricks dialect, Schema schema) throws Exception;
	}

	static String env(String key) {
		String value = System.getenv("SQLAPP_DATABRICKS_" + key);
		if (value == null || value.isBlank())
			throw new IllegalStateException("Missing " + key);
		return value;
	}

	static void withSchema(Scenario scenario) throws Exception {
		Properties p = new Properties();
		p.setProperty("httpPath", env("HTTP_PATH"));
		p.setProperty("AuthMech", "3");
		p.setProperty("UID", "token");
		p.setProperty("PWD", env("TOKEN"));
		p.setProperty("LogLevel", "0");
		try (Connection connection = DriverManager.getConnection("jdbc:databricks://" + env("HOST") + ":443", p);
				Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(180);
			Databricks dialect = (Databricks) DialectResolver.getInstance().getDialect(connection);
			Schema schema = new Schema("sqlapp_verify_" + UUID.randomUUID().toString().replace("-", ""))
					.setCatalogName(env("CATALOG"));
			String name = dialect.getObjectFullName(schema.getCatalogName(), schema.getName());
			statement.execute("CREATE SCHEMA " + name);
			Throwable failure = null;
			try {
				scenario.run(connection, dialect, schema);
			} catch (Exception | Error ex) {
				failure = ex;
				throw ex;
			} finally {
				try {
					statement.execute("DROP SCHEMA " + name + " CASCADE");
					System.out.println("LIVE_SCHEMA_CLEANUP=PASS");
				} catch (Exception ex) {
					if (failure != null)
						failure.addSuppressed(ex);
					else
						throw ex;
				}
			}
		}
	}
}
