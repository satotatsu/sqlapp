/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mariadb.rehearsal;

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
import com.sqlapp.data.schemas.ColumnRenameDeclaration;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsal;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions.RehearsalStatement;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult;

/**
 * DDL rehearsal on a real, empty MariaDB server. Runs only when
 * {@code SQLAPP_TEST_MARIADB_REHEARSAL_URL} (with {@code _USER} and
 * {@code _PASSWORD}) names a disposable database; the test creates and drops
 * the database (schema) {@code rehearsal_app} there.
 */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_MARIADB_REHEARSAL_URL", matches = ".+")
class MariadbDdlRehearsalIntegrationTest {

	private static final String SCHEMA = "rehearsal_app";

	private static Connection connect() throws SQLException {
		return DriverManager.getConnection(System.getenv("SQLAPP_TEST_MARIADB_REHEARSAL_URL"),
				System.getenv("SQLAPP_TEST_MARIADB_REHEARSAL_USER"),
				System.getenv("SQLAPP_TEST_MARIADB_REHEARSAL_PASSWORD"));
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
		catalog.setProductName(product());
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

	private static String product() {
		return "MariaDB";
	}

	private static long schemaCount() throws SQLException {
		try (Connection connection = connect(); Statement statement = connection.createStatement();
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

	private static Catalog wide(final int major, final Consumer<Schema> customizer) {
		return catalog(major, s -> {
			final Table customer = s.getTables().get("customer");
			customer.getColumns().add(new Column("code").setDataType(DataType.VARCHAR).setLength(10));
			customer.getColumns().add(new Column("status").setDataType(DataType.INT));
			customer.getColumns().add(new Column("legacy_note").setDataType(DataType.VARCHAR).setLength(50));
			final Table audit = new Table("audit_log");
			audit.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
			audit.setPrimaryKey(audit.getColumns().get("id"));
			s.getTables().add(audit);
			customizer.accept(s);
		});
	}

	@Test
	void broadChangeSetPasses() throws SQLException {
		final int major = major();
		final Catalog before = wide(major, s -> {
		});
		final Catalog after = wide(major, s -> {
			final Table customer = s.getTables().get("customer");
			customer.getColumns().get("name").setLength(200);
			customer.getColumns().get("status").setNotNull(true);
			customer.getColumns().remove("legacy_note");
			customer.getColumns().add(new Column("email").setDataType(DataType.VARCHAR).setLength(200));
			customer.getConstraints().addUniqueConstraint("uk_customer_code", customer.getColumns().get("code"));
			customer.getConstraints().addCheckConstraint("ck_customer_status", "status >= 0");
			customer.getConstraints().remove("fk_customer_region");
			customer.getIndexes().add("ix_customer_name", customer.getColumns().get("name"));
			s.getTables().remove("audit_log");
			final Table invoice = new Table("invoice");
			invoice.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
			invoice.getColumns().add(new Column("customer_id").setDataType(DataType.INT).setNotNull(true));
			invoice.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(12).setScale(2));
			invoice.setPrimaryKey(invoice.getColumns().get("id"));
			invoice.getConstraints().addForeignKeyConstraint("fk_invoice_customer",
					invoice.getColumns().get("customer_id"), customer.getColumns().get("id"));
			s.getTables().add(invoice);
		});
		final DdlRehearsalResult result = DdlRehearsal.run(before, after, DdlRehearsalOptions.of(DATA_SOURCE));
		assertEquals(DdlRehearsalResult.Status.PASSED, result.status(),
				() -> result.reason() + " " + result.firstFailure() + " "
						+ (result.drift() == null ? "" : result.drift().findings()));
		assertEquals(DdlRehearsalResult.Cleanup.DROPPED, result.cleanup(), result.cleanupMessage());
		assertEquals(0, schemaCount());
	}

	@Test
	void declaredColumnRenamePasses() throws SQLException {
		final int major = major();
		final Catalog before = wide(major, s -> {
		});
		final Catalog after = wide(major, s -> s.getTables().get("customer").getColumns().get("code")
				.setName("customer_code"));
		final DefaultSchemaEqualsHandler handler = new DefaultSchemaEqualsHandler()
				.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT)
				.setColumnRenameDeclarations(ColumnRenameDeclarations.of(List.of(
						new ColumnRenameDeclaration(null, SCHEMA, "customer", "code", "customer_code", null))));
		final DdlRehearsalResult result = DdlRehearsal.run(before, after,
				DdlRehearsalOptions.of(DATA_SOURCE).withEqualsHandler(handler));
		assertEquals(DdlRehearsalResult.Status.PASSED, result.status(),
				() -> result.reason() + " " + result.firstFailure() + " "
						+ (result.drift() == null ? "" : result.drift().findings()));
		assertTrue(result.statements().stream().anyMatch(statement -> statement.sql().contains("customer_code") && !statement.sql().contains("DROP")),
				() -> result.statements().toString());
		assertEquals(0, schemaCount());
	}

	@Test
	void unsupportedStatementFails() throws SQLException {
		final int major = major();
		final DdlRehearsalResult result = DdlRehearsal.run(catalog(major, s -> {
		}), catalog(major, s -> {
		}), DdlRehearsalOptions.of(DATA_SOURCE).withStatements(List.of(new RehearsalStatement("V2.sql#1",
				"ALTER TABLE " + SCHEMA + ".customer ALTER COLUMN name TYPE VARCHAR(10)"))));
		assertEquals(DdlRehearsalResult.Status.FAILED, result.status());
		assertEquals("42000", result.firstFailure().sqlState());
		assertFalse(result.policyPassed());
		assertTrue(result.cleanup() == DdlRehearsalResult.Cleanup.DROPPED, result.cleanupMessage());
		assertEquals(0, schemaCount());
	}
}
