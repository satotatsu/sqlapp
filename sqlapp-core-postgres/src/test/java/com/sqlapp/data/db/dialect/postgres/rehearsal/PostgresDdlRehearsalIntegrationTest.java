/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.rehearsal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsal;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions.RehearsalStatement;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult;

/**
 * DDL rehearsal on a real, empty PostgreSQL database. Runs only when
 * {@code SQLAPP_TEST_POSTGRES_REHEARSAL_URL} (with {@code _USER} and
 * {@code _PASSWORD}) names a disposable database; the test creates and drops
 * the schema {@code rehearsal_app} there.
 */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_POSTGRES_REHEARSAL_URL", matches = ".+")
class PostgresDdlRehearsalIntegrationTest {

	private static final String SCHEMA = "rehearsal_app";

	private static Connection connect() throws SQLException {
		return DriverManager.getConnection(System.getenv("SQLAPP_TEST_POSTGRES_REHEARSAL_URL"),
				System.getenv("SQLAPP_TEST_POSTGRES_REHEARSAL_USER"),
				System.getenv("SQLAPP_TEST_POSTGRES_REHEARSAL_PASSWORD"));
	}

	private static final DataSource DATA_SOURCE = new DataSource() {
		@Override
		public Connection getConnection() throws SQLException {
			return connect();
		}

		@Override
		public Connection getConnection(final String username, final String password) throws SQLException {
			return connect();
		}

		@Override
		public PrintWriter getLogWriter() {
			return null;
		}

		@Override
		public void setLogWriter(final PrintWriter out) {
		}

		@Override
		public void setLoginTimeout(final int seconds) {
		}

		@Override
		public int getLoginTimeout() {
			return 0;
		}

		@Override
		public Logger getParentLogger() {
			return Logger.getGlobal();
		}

		@Override
		public <T> T unwrap(final Class<T> iface) {
			return null;
		}

		@Override
		public boolean isWrapperFor(final Class<?> iface) {
			return false;
		}
	};

	private static Catalog catalog(final int major, final Consumer<Schema> customizer) {
		final Catalog catalog = new Catalog(null);
		catalog.setProductName("PostgreSQL");
		catalog.setProductMajorVersion(major);
		final Schema schema = new Schema(SCHEMA);
		catalog.getSchemas().add(schema);
		final Table region = new Table("region");
		region.getColumns().add(new Column("code").setDataType(DataType.INT).setNotNull(true));
		region.setPrimaryKey(region.getColumns().get("code"));
		schema.getTables().add(region);
		final Table customer = new Table("customer");
		customer.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		customer.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(100));
		customer.getColumns().add(new Column("region_code").setDataType(DataType.INT));
		customer.setPrimaryKey(customer.getColumns().get("id"));
		customer.getConstraints().addForeignKeyConstraint("fk_customer_region",
				customer.getColumns().get("region_code"), region.getColumns().get("code"));
		schema.getTables().add(customer);
		customizer.accept(schema);
		return catalog;
	}

	private static int major() throws SQLException {
		try (Connection connection = connect()) {
			return connection.getMetaData().getDatabaseMajorVersion();
		}
	}

	private static long schemaCount() throws SQLException {
		try (Connection connection = connect();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(
						"SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = '" + SCHEMA + "'")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	@Test
	void generatedDiffWithForeignKeysPassesAndIsCleanedUp() throws SQLException {
		final int major = major();
		final Catalog before = catalog(major, s -> {
		});
		final Catalog after = catalog(major, s -> {
			final Table customer = s.getTables().get("customer");
			customer.getColumns().add(new Column("email").setDataType(DataType.VARCHAR).setLength(200));
			customer.getIndexes().add("ix_customer_name", customer.getColumns().get("name"));
		});
		final DdlRehearsalResult result = DdlRehearsal.run(before, after, DdlRehearsalOptions.of(DATA_SOURCE));
		assertEquals(DdlRehearsalResult.Status.PASSED, result.status(),
				() -> result.reason() + " " + (result.drift() == null ? "" : result.drift().findings()));
		assertEquals(List.of(SCHEMA), result.createdSchemas());
		assertEquals(DdlRehearsalResult.Cleanup.DROPPED, result.cleanup(), result.cleanupMessage());
		assertEquals(0, schemaCount());
	}

	@Test
	void unsupportedStatementFails() throws SQLException {
		final int major = major();
		final DdlRehearsalResult result = DdlRehearsal.run(catalog(major, s -> {
		}), catalog(major, s -> {
		}), DdlRehearsalOptions.of(DATA_SOURCE).withStatements(List.of(
				new RehearsalStatement("V2.sql#1", "ALTER TABLE " + SCHEMA + ".customer MODIFY name VARCHAR(10)"))));
		assertEquals(DdlRehearsalResult.Status.FAILED, result.status());
		assertEquals("42601", result.firstFailure().sqlState());
		assertFalse(result.policyPassed());
		assertTrue(result.cleanup() == DdlRehearsalResult.Cleanup.DROPPED, result.cleanupMessage());
		assertEquals(0, schemaCount());
	}
}
