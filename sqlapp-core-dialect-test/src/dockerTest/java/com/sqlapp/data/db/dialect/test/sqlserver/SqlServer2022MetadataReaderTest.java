/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.sqlserver.SqlServer2022;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/** Verifies the SQL Server 2022 metadata path and Ledger catalog columns. */
class SqlServer2022MetadataReaderTest {
	private static final String DATABASE_NAME = "METADATA_READER_2022_TEST";
	private static final MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());

	@BeforeAll
	static void startContainer() throws SQLException {
		ReusableTestcontainers.start(SQL_SERVER);
		try (Connection connection = SQL_SERVER.createConnection("");
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE " + DATABASE_NAME);
		}
	}

	@AfterAll
	static void stopContainer() {
		ReusableTestcontainers.stop(SQL_SERVER);
	}

	@Test
	void partitionMetadataRoundTripAndQueryCounts() throws Exception {
		try (Connection connection = DriverManager.getConnection(
				SQL_SERVER.getJdbcUrl() + ";databaseName=" + DATABASE_NAME, SQL_SERVER.getUsername(),
				SQL_SERVER.getPassword())) {
			SqlServerMetadataAuditAssertions.verify(connection);
			com.sqlapp.data.db.dialect.test.SequenceMetadataAuditAssertions.verify(connection, false);
		}
	}

	@Test
	void testReadsLedgerMetadataOnSqlServer2022() throws SQLException {
		try (Connection connection = DriverManager.getConnection(
				SQL_SERVER.getJdbcUrl() + ";databaseName=" + DATABASE_NAME, SQL_SERVER.getUsername(),
				SQL_SERVER.getPassword()); Statement statement = connection.createStatement()) {
			statement.execute("""
					CREATE TABLE METADATA_LEDGER_2022 (
						ID BIGINT NOT NULL PRIMARY KEY,
						VALUE NVARCHAR(100) NOT NULL
					) WITH (LEDGER = ON (APPEND_ONLY = ON))
					""");
			statement.execute("CREATE VIEW METADATA_LEDGER_2022_VIEW AS SELECT ID, VALUE FROM METADATA_LEDGER_2022");
			statement.execute("""
					CREATE PROCEDURE METADATA_2022_PROCEDURE @P_ID BIGINT AS
					SELECT VALUE FROM METADATA_LEDGER_2022 WHERE ID = @P_ID
					""");

			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertInstanceOf(SqlServer2022.class, dialect);
			var reader = dialect.getCatalogReader();
			reader.setCatalogName(connection.getCatalog());
			Catalog catalog = reader.getAllFull(connection).stream()
					.filter(current -> connectionCatalogEquals(connection, current)).findFirst().orElseThrow();
			Table table = catalog.getSchemas().get("dbo").getTables().get("METADATA_LEDGER_2022");
			assertNotNull(table);
			assertEquals("APPEND_ONLY_LEDGER_TABLE", table.getSpecifics().get("ledger_type"));
			var schema = catalog.getSchemas().get("dbo");
			var view = schema.getViews().get("METADATA_LEDGER_2022_VIEW");
			assertNotNull(view);
			assertNotNull(view.getColumns().get("VALUE"));
			assertTrue(
					String.join("\n", view.getStatement()).toUpperCase(Locale.ROOT).contains("METADATA_LEDGER_2022"));
			var procedure = schema.getProcedures().get("METADATA_2022_PROCEDURE");
			assertNotNull(procedure);
			assertNotNull(procedure.getArguments().get("@P_ID"));
			assertTrue(String.join("\n", procedure.getStatement()).toUpperCase(Locale.ROOT)
					.contains("METADATA_LEDGER_2022"));
		}
	}

	private boolean connectionCatalogEquals(final Connection connection, final Catalog catalog) {
		try {
			return connection.getCatalog().equalsIgnoreCase(catalog.getName());
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * A trigger read from SQL Server is created again from the generated SQL and
	 * works.
	 */
	@Test
	void triggerRoundTrip() throws Exception {
		try (Connection connection = DriverManager.getConnection(
				SQL_SERVER.getJdbcUrl() + ";databaseName=" + DATABASE_NAME, SQL_SERVER.getUsername(),
				SQL_SERVER.getPassword()); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE dbo.trg_items (id int NOT NULL PRIMARY KEY)");
			statement.execute("CREATE TABLE dbo.trg_audit (id int)");
			statement.execute("CREATE TRIGGER dbo.trg_items_audit ON dbo.trg_items AFTER INSERT, UPDATE AS"
					+ " INSERT INTO dbo.trg_audit SELECT id FROM inserted");
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			final var reader = dialect.getCatalogReader().getSchemaReader().getTriggerReader();
			reader.setSchemaName("dbo");
			reader.setObjectName("trg_items_audit");
			final var trigger = reader.getAll(connection).getFirst();
			assertEquals("STATEMENT", trigger.getActionOrientation());
			final com.sqlapp.data.db.sql.SqlFactory<com.sqlapp.data.schemas.Trigger> factory = dialect
					.createSqlFactoryRegistry().getSqlFactory(trigger, com.sqlapp.data.db.sql.SqlType.CREATE);
			final String create = factory.createSql(trigger).getFirst().getSqlText();
			assertTrue(!create.toUpperCase(Locale.ROOT).contains("FOR EACH ROW"), create);
			statement.execute("DROP TRIGGER dbo.trg_items_audit");
			statement.execute(create);
			// One statement inserting two rows: the trigger runs once and sees both.
			statement.execute("INSERT INTO dbo.trg_items VALUES (1), (2)");
			try (var rows = statement.executeQuery("SELECT COUNT(*) FROM dbo.trg_audit")) {
				rows.next();
				assertEquals(2, rows.getInt(1), create);
			}
		}
	}

	/**
	 * Widening a collated NOT NULL column and relaxing another column of a
	 * system-versioned table, read from the database: the generated ALTER runs,
	 * keeps the collation and nullability, and SQL Server applies it to the history
	 * table while versioning stays on.
	 */
	@Test
	void temporalColumnChangeKeepsCollationAndNullability() throws Exception {
		try (Connection connection = DriverManager.getConnection(
				SQL_SERVER.getJdbcUrl() + ";databaseName=" + DATABASE_NAME, SQL_SERVER.getUsername(),
				SQL_SERVER.getPassword()); Statement statement = connection.createStatement()) {
			statement.execute("""
					CREATE TABLE dbo.tmp_items (
						id int NOT NULL PRIMARY KEY,
						name varchar(20) COLLATE Japanese_CI_AS NOT NULL,
						note nvarchar(10) NOT NULL,
						valid_from datetime2 GENERATED ALWAYS AS ROW START NOT NULL,
						valid_to datetime2 GENERATED ALWAYS AS ROW END NOT NULL,
						PERIOD FOR SYSTEM_TIME (valid_from, valid_to)
					) WITH (SYSTEM_VERSIONING = ON (HISTORY_TABLE = dbo.tmp_items_history))
					""");
			statement.execute("INSERT INTO dbo.tmp_items (id, name, note) VALUES (1, 'a', N'x')");
			statement.execute("UPDATE dbo.tmp_items SET name = 'b' WHERE id = 1");
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			final Table original = readTable(dialect, connection, "tmp_items");
			assertEquals("Japanese_CI_AS", original.getColumns().get("name").getCollation());
			final Table target = original.clone();
			target.getColumns().get("name").setLength(40);
			target.getColumns().get("note").setNotNull(false);
			final com.sqlapp.data.db.sql.SqlFactory<Table> factory = dialect.createSqlFactoryRegistry()
					.getSqlFactory(target, com.sqlapp.data.db.sql.SqlType.ALTER);
			final var operations = factory.createDiffSql(original.diff(target));
			final var sql = new StringBuilder();
			for (final var operation : operations) {
				sql.append(operation.getSqlText()).append('\n');
				statement.execute(operation.getSqlText());
			}
			assertEquals(2, operations.size(), sql.toString());
			final Table altered = readTable(dialect, connection, "tmp_items");
			final Table history = readTable(dialect, connection, "tmp_items_history");
			for (final Table table : java.util.List.of(altered, history)) {
				final Column name = table.getColumns().get("name");
				assertEquals(40, name.getLength().intValue(), table.getName() + "\n" + sql);
				assertEquals("Japanese_CI_AS", name.getCollation(), table.getName() + "\n" + sql);
				assertTrue(name.isNotNull(), table.getName() + "\n" + sql);
				assertTrue(!table.getColumns().get("note").isNotNull(), table.getName() + "\n" + sql);
			}
			try (var rows = statement
					.executeQuery("SELECT temporal_type_desc FROM sys.tables WHERE name = 'tmp_items'")) {
				rows.next();
				assertEquals("SYSTEM_VERSIONED_TEMPORAL_TABLE", rows.getString(1), sql.toString());
			}
			statement.execute("INSERT INTO dbo.tmp_items (id, name, note) VALUES (2, REPLICATE('z', 40), NULL)");
			try (var rows = statement.executeQuery("SELECT COUNT(*) FROM dbo.tmp_items_history")) {
				rows.next();
				assertEquals(1, rows.getInt(1), sql.toString());
			}
			// Reading again finds nothing left to change.
			final var again = altered.diff(target, new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler());
			assertTrue(!again.getState().isChanged(), again.toString());
		}
	}

	/**
	 * CREATE TABLE keeps a column collation other than the database default; with
	 * the catalog known the default one is left out, without it every collation is
	 * written.
	 */
	@Test
	void createTableKeepsColumnCollations() throws Exception {
		try (Connection connection = DriverManager.getConnection(
				SQL_SERVER.getJdbcUrl() + ";databaseName=" + DATABASE_NAME, SQL_SERVER.getUsername(),
				SQL_SERVER.getPassword()); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE dbo.coll_items (id int NOT NULL PRIMARY KEY,"
					+ " name varchar(20) COLLATE Japanese_CI_AS NOT NULL, code varchar(10), note nvarchar(max))");
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			final String databaseDefault;
			try (var rows = statement
					.executeQuery("SELECT CAST(DATABASEPROPERTYEX(DB_NAME(), 'Collation') AS nvarchar(128))")) {
				rows.next();
				databaseDefault = rows.getString(1);
			}
			final Table read = readTable(dialect, connection, "coll_items");
			assertEquals(databaseDefault, read.getColumns().get("code").getCollation());
			final var catalog = new Catalog();
			catalog.setCollation(databaseDefault);
			final var schema = new Schema("dbo");
			catalog.getSchemas().add(schema);
			schema.getTables().add(read);
			final var registry = dialect.createSqlFactoryRegistry();
			final String create = registry.createSql(read, com.sqlapp.data.db.sql.SqlType.CREATE).getFirst()
					.getSqlText();
			assertTrue(create.contains("COLLATE Japanese_CI_AS") && !create.contains("COLLATE " + databaseDefault),
					create);
			final Table detached = readTable(dialect, connection, "coll_items");
			final String everything = registry.createSql(detached, com.sqlapp.data.db.sql.SqlType.CREATE).getFirst()
					.getSqlText();
			assertTrue(everything.contains("COLLATE " + databaseDefault), everything);
			statement.execute("DROP TABLE dbo.coll_items");
			statement.execute(create);
			final Table again = readTable(dialect, connection, "coll_items");
			assertEquals("Japanese_CI_AS", again.getColumns().get("name").getCollation(), create);
			assertEquals(databaseDefault, again.getColumns().get("code").getCollation(), create);
			assertEquals(databaseDefault, again.getColumns().get("note").getCollation(), create);
		}
	}

	private static Table readTable(final Dialect dialect, final Connection connection, final String name) {
		final var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName("dbo");
		reader.setObjectName(name);
		return reader.getAllFull(connection).getFirst();
	}
}
