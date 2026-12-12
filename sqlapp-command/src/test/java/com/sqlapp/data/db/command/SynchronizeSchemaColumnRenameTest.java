/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.DataSourceSqlExecutor;
import com.sqlapp.data.db.sql.SqlExecutor;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.Table;

/**
 * synchronizeSchema with column rename declarations against an in-memory
 * HSQLDB: the database is the schema before the change and the Schema model
 * after it.
 */
class SynchronizeSchemaColumnRenameTest {

	@TempDir
	Path directory;

	private JDBCDataSource dataSource;

	@BeforeEach
	void createDatabase() throws SQLException {
		dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:" + UUID.randomUUID());
		dataSource.setUser("SA");
		dataSource.setPassword("");
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute(
					"CREATE TABLE CUSTOMERS (ID INTEGER NOT NULL, FAX_NUMBER VARCHAR(20), CONSTRAINT PK_CUSTOMERS PRIMARY KEY (ID))");
			statement.execute("INSERT INTO CUSTOMERS (ID, FAX_NUMBER) VALUES (1, '03-1234-5678')");
		}
	}

	private static Table customers(final String faxColumn) {
		final Table table = new Table("CUSTOMERS");
		table.setCatalogName("PUBLIC");
		table.setSchemaName("PUBLIC");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column(faxColumn).setDataType(DataType.VARCHAR).setLength(20));
		table.setPrimaryKey("PK_CUSTOMERS", table.getColumns().get("ID"));
		return table;
	}

	private Path renames(final String table, final String from, final String to) throws Exception {
		final Path file = directory.resolve("renames.yaml");
		Files.writeString(file, """
				formatVersion: 1
				columns:
				  - table: {catalog: PUBLIC, schema: PUBLIC, name: %s}
				    from: %s
				    to: %s
				""".formatted(table, from, to));
		return file;
	}

	private SynchronizeSchemaCommand command(final Table target, final List<String> executed) {
		final SynchronizeSchemaCommand command = new SynchronizeSchemaCommand();
		command.setDataSource(dataSource);
		command.setSchemaObjects(List.of(target));
		final SqlExecutor executor = new DataSourceSqlExecutor(dataSource);
		command.setSqlExecutor(new SqlExecutor() {
			@Override
			public void execute(final SqlOperation... operations) throws Exception {
				for (final SqlOperation operation : operations) {
					executed.add(operation.getSqlText());
				}
				executor.execute(operations);
			}
		});
		return command;
	}

	private List<String> columns() throws SQLException {
		final List<String> names = new ArrayList<>();
		try (Connection connection = dataSource.getConnection();
				ResultSet result = connection.getMetaData().getColumns(null, "PUBLIC", "CUSTOMERS", null)) {
			while (result.next()) {
				names.add(result.getString("COLUMN_NAME"));
			}
		}
		return names;
	}

	private String fax(final String column) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("SELECT " + column + " FROM CUSTOMERS WHERE ID = 1")) {
			assertTrue(result.next());
			return result.getString(1);
		}
	}

	@Test
	void declaredRenameKeepsTheData() throws Exception {
		final List<String> executed = new ArrayList<>();
		final SynchronizeSchemaCommand command = command(customers("FAX"), executed);
		command.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT);
		command.setColumnRenamesFile(renames("CUSTOMERS", "FAX_NUMBER", "FAX").toFile());
		command.run();
		assertEquals(List.of("ID", "FAX"), columns());
		assertEquals("03-1234-5678", fax("FAX"));
		final String sql = String.join("\n", executed).toUpperCase();
		assertTrue(sql.contains("RENAME"), sql);
		assertFalse(sql.contains("DROP"), sql);
		assertEquals(1, command.getColumnRenameCheck().applied().size());
		assertTrue(command.getColumnRenameCheck().warnings().isEmpty());
	}

	@Test
	void withoutDeclarationsTheColumnIsDroppedAndAdded() throws Exception {
		final List<String> executed = new ArrayList<>();
		command(customers("FAX"), executed).run();
		assertEquals(List.of("ID", "FAX"), columns());
		final String sql = String.join("\n", executed).toUpperCase();
		assertTrue(sql.contains("DROP"), sql);
		assertFalse(sql.contains("RENAME"), sql);
	}

	@Test
	void alreadyAppliedDeclarationIsAWarning() throws Exception {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("ALTER TABLE CUSTOMERS ALTER COLUMN FAX_NUMBER RENAME TO FAX");
		}
		final List<String> executed = new ArrayList<>();
		final SynchronizeSchemaCommand command = command(customers("FAX"), executed);
		command.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT);
		command.setColumnRenamesFile(renames("CUSTOMERS", "FAX_NUMBER", "FAX").toFile());
		command.run();
		assertTrue(executed.isEmpty(), executed.toString());
		assertEquals(ColumnRenameDeclarations.RENAME_ALREADY_APPLIED,
				command.getColumnRenameCheck().warnings().get(0).code());
	}

	@Test
	void unusedDeclarationIsAWarning() throws Exception {
		final List<String> executed = new ArrayList<>();
		final SynchronizeSchemaCommand command = command(customers("FAX"), executed);
		command.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT);
		command.setColumnRenamesFile(renames("ORDERS", "NOTE", "MEMO").toFile());
		command.run();
		assertEquals(ColumnRenameDeclarations.RENAME_UNUSED, command.getColumnRenameCheck().warnings().get(0).code());
	}

	@Test
	void contradictionFailsBeforeAnySqlRuns() throws Exception {
		final List<String> executed = new ArrayList<>();
		final Table target = customers("FAX");
		target.getColumns().add(new Column("FAX_NUMBER").setDataType(DataType.VARCHAR).setLength(20));
		final SynchronizeSchemaCommand command = command(target, executed);
		command.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT);
		command.setColumnRenamesFile(renames("CUSTOMERS", "FAX_NUMBER", "FAX").toFile());
		final Exception e = assertThrows(Exception.class, command::run);
		assertTrue(messages(e).contains("FAX_NUMBER"), messages(e));
		assertTrue(executed.isEmpty(), executed.toString());
		assertEquals(List.of("ID", "FAX_NUMBER"), columns());
	}

	@Test
	void declarationsWithoutExplicitFail() throws Exception {
		final List<String> executed = new ArrayList<>();
		final SynchronizeSchemaCommand command = command(customers("FAX"), executed);
		command.setColumnRenamesFile(renames("CUSTOMERS", "FAX_NUMBER", "FAX").toFile());
		final Exception e = assertThrows(Exception.class, command::run);
		assertTrue(messages(e).contains("EXPLICIT"), messages(e));
		assertTrue(executed.isEmpty(), executed.toString());
		assertEquals(List.of("ID", "FAX_NUMBER"), columns());
	}

	private static String messages(final Throwable e) {
		final StringBuilder builder = new StringBuilder();
		for (Throwable t = e; t != null; t = t.getCause()) {
			builder.append(t.getMessage()).append('\n');
		}
		return builder.toString();
	}
}
