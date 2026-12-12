/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mysql;

import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.mysql.MySQLContainer;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.db.dialect.test.MySqlFamilyTransformIntegrationSupport;

public abstract class MySqlTransformIntegrationSupport extends MySqlFamilyTransformIntegrationSupport {
	private MySQLContainer mysql;

	protected abstract String image();

	@Override
	protected int lowerCaseTableNames() {
		return 0;
	}

	@BeforeAll
	protected void start() {
		mysql = ReusableTestcontainers.configure(new MySQLContainer(image())
				.withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_bin",
						"--default-time-zone=+00:00", "--lower-case-table-names=" + lowerCaseTableNames())
				.withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true")
				.withUrlParam("useServerPrepStmts", "true"));
		ReusableTestcontainers.start(mysql);
		try (var connection = mysql.createConnection("")) {
			System.out.println("Transform test server: " + connection.getMetaData().getDatabaseProductVersion());
		} catch (SQLException failure) {
			throw new IllegalStateException(failure);
		}
	}

	@AfterAll
	protected void stop() {
		if (mysql != null)
			ReusableTestcontainers.stop(mysql);
	}

	@Override
	protected Connection connection() throws SQLException {
		return adaptConnection(mysql.createConnection(""));
	}

	protected Connection adaptConnection(Connection connection) throws SQLException {
		return connection;
	}

	@Override
	protected javax.sql.DataSource dataSource() throws SQLException {
		var source = new com.mysql.cj.jdbc.MysqlDataSource();
		source.setURL(mysql.getJdbcUrl());
		source.setUser(mysql.getUsername());
		source.setPassword(mysql.getPassword());
		return source;
	}
}
