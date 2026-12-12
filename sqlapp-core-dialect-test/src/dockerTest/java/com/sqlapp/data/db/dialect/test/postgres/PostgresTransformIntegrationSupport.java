/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.testcontainers.postgresql.PostgreSQLContainer;
import com.sqlapp.data.db.dialect.test.PostgresFamilyTransformIntegrationSupport;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * Each class owns its test cluster, including schemas and the temporary
 * privilege-test role.
 */
public abstract class PostgresTransformIntegrationSupport extends PostgresFamilyTransformIntegrationSupport {
	private PostgreSQLContainer postgres;

	protected abstract String image();

	protected PostgreSQLContainer newContainer() {
		return new PostgreSQLContainer(image());
	}

	@BeforeAll
	protected void start() {
		postgres = ReusableTestcontainers.configure(newContainer());
		ReusableTestcontainers.start(postgres);
		try (var connection = postgres.createConnection("")) {
			System.out.println("Transform test server: " + connection.getMetaData().getDatabaseProductVersion());
		} catch (SQLException failure) {
			throw new IllegalStateException(failure);
		}
	}

	@AfterAll
	protected void stop() {
		if (postgres != null)
			ReusableTestcontainers.stop(postgres);
	}

	protected Connection adaptConnection(Connection connection) throws SQLException {
		return connection;
	}

	@Override
	protected Connection openConnection() throws SQLException {
		return adaptConnection(postgres.createConnection(""));
	}

	@Override
	protected javax.sql.DataSource dataSource() throws SQLException {
		var source = new org.postgresql.ds.PGSimpleDataSource();
		source.setURL(postgres.getJdbcUrl());
		source.setUser(postgres.getUsername());
		source.setPassword(postgres.getPassword());
		return source;
	}
}
