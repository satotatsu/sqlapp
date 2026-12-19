/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.jdbc.client.SchemaDeclaration;
import com.sqlapp.jdbc.client.SqlappJdbcClient;
import com.sqlapp.jdbc.client.WriteException;
import com.sqlapp.jdbc.client.WriteOptions;

class SqlappJdbcSqlServer2022Test extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense()));
	}

	private static final WriteOptions PRESERVE = WriteOptions.defaults().preserveGeneratedValues();

	/** The server rejects an explicit value when the setting is OFF. */
	private void assertSettingIsOff(final Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			final SQLException e = assertThrows(SQLException.class, () -> statement
					.execute("INSERT INTO JC_EMP (ID, CODE, DEPT_ID) VALUES (9999, 'OFF', 1)"));
			assertEquals(544, e.getErrorCode(), e.getMessage());
		}
	}

	@Test
	void settingIsOffAfterSuccessAndFailure() throws SQLException {
		client.insert(new Emp(6001L, "I1", "a"), PRESERVE);
		try (Connection connection = dataSource.getConnection()) {
			assertSettingIsOff(connection);
		}
		assertThrows(WriteException.class, () -> client.insert(new Emp(6002L, "I1", "duplicate code"), PRESERVE));
		try (Connection connection = dataSource.getConnection()) {
			assertSettingIsOff(connection);
		}
		client.insert(new Emp(null, "I2", "generated"));
	}

	@Test
	void mergeOnTheIdentityKey() throws SQLException {
		client.merge(new Emp(6100L, "M1", "inserted"));
		client.merge(new Emp(6100L, "M1", "updated"));
		assertEquals("updated", find("M1").name);
		assertEquals(6100L, find("M1").id);
		try (Connection connection = dataSource.getConnection()) {
			assertSettingIsOff(connection);
		}
	}

	@Test
	void borrowedConnectionNeedsTheDeclaration() throws SQLException {
		final Catalog catalog = (Catalog) SchemaDeclaration.builder().declare(Dept.class, Emp.class)
				.database("Microsoft SQL Server", 16, 0).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile()
				.candidate();
		try (Connection connection = dataSource.getConnection()) {
			connection.setAutoCommit(false);
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).schema(catalog)
					.register(Dept.class, Emp.class).build();
			assertThrows(WriteException.class, () -> borrowed.insert(new Emp(6200L, "W1", "a"), PRESERVE));
			borrowed.insert(new Emp(6200L, "W1", "a"), PRESERVE.identityInsertInitiallyOff());
			assertSettingIsOff(connection);
			connection.rollback();
			connection.setAutoCommit(true);
		}
		assertNull(find("W1"));
	}
}
