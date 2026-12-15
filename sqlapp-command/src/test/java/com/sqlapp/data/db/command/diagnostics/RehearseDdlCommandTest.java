/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult;

/**
 * {@link RehearseDdlCommand} against a disposable in-memory HSQLDB database.
 */
class RehearseDdlCommandTest {
	private static final String PASSWORD = "SECRET-PASSWORD-123";

	@TempDir
	Path dir;

	private JDBCDataSource dataSource;

	@BeforeEach
	void createDatabase() {
		dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:rehearse" + UUID.randomUUID().toString().replace("-", ""));
		dataSource.setUser("SA");
		dataSource.setPassword("");
	}

	@AfterEach
	void dropDatabase() throws SQLException {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("SHUTDOWN");
		}
	}

	private long userTables() throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE "
						+ "TABLE_SCHEMA NOT IN ('INFORMATION_SCHEMA', 'SYSTEM_LOBS')")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private File schemaFile(final String name, final Consumer<Table> customizer) throws Exception {
		final Catalog catalog = new Catalog("PUBLIC");
		catalog.setProductName("HSQL Database Engine");
		catalog.setProductMajorVersion(2);
		catalog.setProductMinorVersion(7);
		final Schema schema = new Schema("PUBLIC");
		catalog.getSchemas().add(schema);
		final Table table = new Table("CUSTOMER");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(100));
		schema.getTables().add(table);
		customizer.accept(table);
		final File file = dir.resolve(name).toFile();
		catalog.writeXml(file);
		return file;
	}

	private RehearseDdlCommand command() throws Exception {
		final RehearseDdlCommand command = new RehearseDdlCommand();
		command.setDataSource(dataSource);
		command.setBeforeSchemaFile(schemaFile("before.xml", t -> {
		}));
		command.setAfterSchemaFile(schemaFile("after.xml",
				t -> t.getColumns().add(new Column("EMAIL").setDataType(DataType.VARCHAR).setLength(200))));
		command.setRehearsalEnabled(true);
		command.setReportFile(dir.resolve("rehearsal.json").toFile());
		command.setMarkdownReportFile(dir.resolve("rehearsal.md").toFile());
		return command;
	}

	@SuppressWarnings("unchecked")
	@Test
	void passingRehearsalWritesReportsAndNormalizedSchema() throws Exception {
		final RehearseDdlCommand command = command();
		command.setNormalizedSchemaFile(dir.resolve("normalized/after.xml").toFile());
		command.run();
		assertEquals(DdlRehearsalResult.Status.PASSED, command.getResult().status());
		final String json = Files.readString(command.getReportFile().toPath(), StandardCharsets.UTF_8);
		final Map<String, Object> map = tools.jackson.databind.json.JsonMapper.builder().build().readValue(json,
				Map.class);
		assertEquals(DdlRehearsalReport.ARTIFACT_TYPE, map.get("artifactType"));
		assertEquals("PASSED", map.get("status"));
		assertEquals("REHEARSAL", map.get("evidence"));
		assertEquals("DROPPED", map.get("cleanup"));
		assertFalse(((List<Object>) map.get("statements")).isEmpty());
		assertNotNull(map.get("drift"));
		assertFalse(json.contains("jdbc:hsqldb"), json);
		assertTrue(Files.readString(command.getMarkdownReportFile().toPath()).contains("PASSED"));
		assertTrue(SchemaUtils.readXml(command.getNormalizedSchemaFile()) instanceof Catalog);
		assertEquals(0, userTables());
	}

	@Test
	void failingSqlFileFailsAfterWritingTheReports() throws Exception {
		final RehearseDdlCommand command = command();
		final File sql = dir.resolve("V2__add_email.sql").toFile();
		Files.writeString(sql.toPath(), "ALTER TABLE CUSTOMER ADD COLUMN EMAIL VARCHAR(200);\n"
				+ "ALTER TABLE NO_SUCH_TABLE ADD COLUMN X INT;\n", StandardCharsets.UTF_8);
		command.setSqlFiles(List.of(sql));
		final DdlRehearsalCommandException e = assertThrows(DdlRehearsalCommandException.class, command::run);
		assertEquals(FailureKind.POLICY_FAILED, e.getFailureKind());
		assertEquals(DdlRehearsalResult.Status.FAILED, e.getResult().status());
		assertEquals("V2__add_email.sql#2", e.getResult().firstFailure().source());
		final String markdown = Files.readString(command.getMarkdownReportFile().toPath());
		assertTrue(markdown.contains("NO_SUCH_TABLE"), markdown);
		assertTrue(Files.readString(command.getReportFile().toPath()).contains("\"FAILED\""));
		assertEquals(0, userTables());
	}

	@Test
	void rehearsalMustBeEnabledAndTheTargetEmpty() throws Exception {
		final RehearseDdlCommand disabled = command();
		disabled.setRehearsalEnabled(false);
		final DdlRehearsalCommandException e = assertThrows(DdlRehearsalCommandException.class, disabled::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, e.getFailureKind());
		assertTrue(e.getMessage().contains("rehearsalEnabled"), e.getMessage());
		assertFalse(disabled.getReportFile().exists());
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE OTHER (ID INT)");
		}
		final RehearseDdlCommand notEmpty = command();
		final DdlRehearsalCommandException e2 = assertThrows(DdlRehearsalCommandException.class, notEmpty::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, e2.getFailureKind());
		assertTrue(e2.getMessage().contains("OTHER"), e2.getMessage());
		assertEquals(1, userTables());
	}

	@Test
	void outputMustNotOverwriteAnInput() throws Exception {
		final RehearseDdlCommand command = command();
		command.setNormalizedSchemaFile(command.getAfterSchemaFile());
		final DdlRehearsalCommandException e = assertThrows(DdlRehearsalCommandException.class, command::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, e.getFailureKind());
		assertFalse(PASSWORD.isEmpty());
	}
}
