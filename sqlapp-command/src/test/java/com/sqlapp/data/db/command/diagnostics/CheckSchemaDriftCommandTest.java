/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.metadata.SchemaReader;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

class CheckSchemaDriftCommandTest {
	@TempDir
	Path dir;

	private File xml(final String name, final Consumer<Table> customizer) throws Exception {
		final Catalog catalog = new Catalog("app");
		catalog.setProductName("PostgreSQL");
		catalog.setProductMajorVersion(16);
		final Schema schema = new Schema("public");
		catalog.getSchemas().add(schema);
		final Table table = new Table("customer");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("status").setDataType(DataType.INT).setDefaultValue("0"));
		schema.getTables().add(table);
		customizer.accept(table);
		final File file = dir.resolve(name).toFile();
		catalog.writeXml(file);
		return file;
	}

	private File expected() throws Exception {
		return xml("expected.xml", t -> {
		});
	}

	private File write(final String name, final String text) throws Exception {
		final File file = dir.resolve(name).toFile();
		Files.writeString(file.toPath(), text, StandardCharsets.UTF_8);
		return file;
	}

	@Test
	void matchingFilesPass() throws Exception {
		final CheckSchemaDriftCommand command = new CheckSchemaDriftCommand();
		command.setExpectedSchemaFile(expected());
		command.setActualSchemaFile(xml("actual.xml", t -> {
		}));
		command.setReportFile(dir.resolve("out/drift.json").toFile());
		command.run();
		assertTrue(command.getResult().policyPassed());
		final Map<String, Object> report = SchemaDriftReport.read(Files.readString(dir.resolve("out/drift.json")));
		assertEquals(SchemaDriftReport.SOURCE_FILE, ((Map<?, ?>) report.get("inputs")).get("actualSource"));
		assertTrue(((List<?>) report.get("findings")).isEmpty());
	}

	@Test
	void policyFailureWritesReportsBeforeFailing() throws Exception {
		final CheckSchemaDriftCommand command = new CheckSchemaDriftCommand();
		command.setExpectedSchemaFile(expected());
		command.setActualSchemaFile(xml("actual.xml", t -> t.getColumns().remove("status")));
		command.setReportFile(dir.resolve("out/drift.json").toFile());
		command.setMarkdownReportFile(dir.resolve("out/drift.md").toFile());
		final SchemaDriftCommandException e = assertThrows(SchemaDriftCommandException.class, command::run);
		assertEquals(FailureKind.POLICY_FAILED, e.getFailureKind());
		assertNotNull(e.getResult());
		final Map<String, Object> report = SchemaDriftReport.read(Files.readString(dir.resolve("out/drift.json")));
		assertEquals(false, report.get("policyPassed"));
		final Map<?, ?> finding = (Map<?, ?>) ((List<?>) report.get("findings")).getFirst();
		assertEquals("DRIFT001", finding.get("ruleId"));
		assertTrue(((String) finding.get("suppressionSnippet")).contains("reason: \"\""));
		final String markdown = Files.readString(dir.resolve("out/drift.md"));
		assertTrue(markdown.contains("DRIFT001"), markdown);
		assertTrue(markdown.contains("not a guarantee"), markdown);
	}

	@Test
	void tamperedReportIsRejected() throws Exception {
		final CheckSchemaDriftCommand command = new CheckSchemaDriftCommand();
		command.setExpectedSchemaFile(expected());
		command.setActualSchemaFile(xml("actual.xml", t -> {
		}));
		command.setReportFile(dir.resolve("drift.json").toFile());
		command.run();
		final String json = Files.readString(dir.resolve("drift.json"));
		final String tampered = json.replaceFirst("\"policyPassed\"\\s*:\\s*true", "\"policyPassed\" : false");
		assertFalse(tampered.equals(json));
		assertThrows(IllegalArgumentException.class, () -> SchemaDriftReport.read(tampered));
	}

	@Test
	void configurationFileWithSuppression() throws Exception {
		expected();
		xml("actual.xml", t -> t.getColumns().add(new Column("note").setDataType(DataType.INT)));
		final File config = write("drift.yaml", """
				expectedSchemaFile: expected.xml
				actualSchemaFile: actual.xml
				reportFile: out/drift.json
				policy:
				  failOnSeverity: WARNING
				  suppressions:
				    - id: note
				      ruleId: DRIFT002
				      target: { catalog: app, schema: public, type: COLUMN, parent: customer, name: note }
				      reason: Added by the reporting team
				""");
		final CheckSchemaDriftCommand command = new CheckSchemaDriftCommand();
		command.setConfigFile(config);
		command.run();
		assertTrue(command.getResult().policyPassed());
		assertTrue(command.getResult().findings().getFirst().isSuppressed());
	}

	@Test
	void indeterminateFailsOnlyWhenRequested() throws Exception {
		final File actual = xml("actual.xml", t -> t.getColumns().get("status").setDefaultValue("'0'::integer"));
		final CheckSchemaDriftCommand lenient = new CheckSchemaDriftCommand();
		lenient.setExpectedSchemaFile(expected());
		lenient.setActualSchemaFile(actual);
		lenient.run();
		assertEquals(1, lenient.getResult().summary().outcomes().get(RuleOutcome.INDETERMINATE));
		final CheckSchemaDriftCommand strict = new CheckSchemaDriftCommand();
		strict.setExpectedSchemaFile(expected());
		strict.setActualSchemaFile(actual);
		strict.setFailOnIndeterminate(true);
		assertEquals(FailureKind.POLICY_FAILED,
				assertThrows(SchemaDriftCommandException.class, strict::run).getFailureKind());
	}

	@Test
	void configurationErrors() throws Exception {
		final CheckSchemaDriftCommand none = new CheckSchemaDriftCommand();
		none.setExpectedSchemaFile(expected());
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(SchemaDriftCommandException.class, none::run).getFailureKind());

		final CheckSchemaDriftCommand both = new CheckSchemaDriftCommand();
		both.setExpectedSchemaFile(expected());
		both.setActualSchemaFile(expected());
		both.setDataSource(new JDBCDataSource());
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(SchemaDriftCommandException.class, both::run).getFailureKind());

		final File config = write("bad.yaml", "expectedSchemaFile: expected.xml\nactualSchemaFile: expected.xml\n"
				+ "url: jdbc:hsqldb:mem:x\n");
		final CheckSchemaDriftCommand unknown = new CheckSchemaDriftCommand();
		unknown.setConfigFile(config);
		final SchemaDriftCommandException e = assertThrows(SchemaDriftCommandException.class, unknown::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, e.getFailureKind());
		assertTrue(e.getMessage().contains("url: unknown key"), e.getMessage());

		final CheckSchemaDriftCommand collision = new CheckSchemaDriftCommand();
		collision.setExpectedSchemaFile(expected());
		collision.setActualSchemaFile(xml("actual.xml", t -> {
		}));
		collision.setReportFile(dir.resolve("expected.xml").toFile());
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(SchemaDriftCommandException.class, collision::run).getFailureKind());
	}

	@Test
	void brokenXmlIsAnInputErrorWithAFailureReport() throws Exception {
		final CheckSchemaDriftCommand command = new CheckSchemaDriftCommand();
		command.setExpectedSchemaFile(expected());
		command.setActualSchemaFile(write("broken.xml", "<catalog"));
		command.setReportFile(dir.resolve("drift.json").toFile());
		assertEquals(FailureKind.INPUT_ERROR,
				assertThrows(SchemaDriftCommandException.class, command::run).getFailureKind());
		final Map<String, Object> report = SchemaDriftReport.read(Files.readString(dir.resolve("drift.json")));
		assertEquals("FAILED", ((Map<?, ?>) report.get("execution")).get("status"));
		assertNull(report.get("policyPassed"));
	}

	// ------------------------------------------------------------------ live

	private static JDBCDataSource database(final String... statements) throws Exception {
		final JDBCDataSource dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:" + UUID.randomUUID());
		dataSource.setUser("SA");
		execute(dataSource, statements);
		return dataSource;
	}

	private static void execute(final JDBCDataSource dataSource, final String... statements) throws Exception {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (final String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	private File snapshot(final JDBCDataSource dataSource, final String name) throws Exception {
		try (Connection connection = dataSource.getConnection()) {
			final SchemaReader reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader()
					.getSchemaReader();
			reader.setCatalogName(connection.getCatalog());
			reader.setSchemaName("PUBLIC");
			final Schema schema = reader.getAllFull(connection).getFirst();
			final File file = dir.resolve(name).toFile();
			schema.writeXml(file);
			return file;
		}
	}

	@Test
	void liveDatabaseAndSnapshotGiveTheSameResult() throws Exception {
		final JDBCDataSource dataSource = database(
				"CREATE TABLE CUSTOMER (ID INT NOT NULL PRIMARY KEY, NAME VARCHAR(100), STATUS INT DEFAULT 0)",
				"CREATE INDEX IX_CUSTOMER_NAME ON CUSTOMER (NAME)");
		final File expected = snapshot(dataSource, "expected.xml");

		final CheckSchemaDriftCommand same = new CheckSchemaDriftCommand();
		same.setExpectedSchemaFile(expected);
		same.setDataSource(dataSource);
		same.setCloseDataSource(false);
		same.setReportFile(dir.resolve("same.json").toFile());
		same.run();
		assertTrue(same.getResult().findings().isEmpty(), () -> same.getResult().findings().toString());
		final Map<String, Object> report = SchemaDriftReport.read(Files.readString(dir.resolve("same.json")));
		final Map<?, ?> inputs = (Map<?, ?>) report.get("inputs");
		assertEquals(SchemaDriftReport.SOURCE_DATABASE, inputs.get("actualSource"));
		assertNotNull(inputs.get("actualReadAt"));
		assertFalse(Files.readString(dir.resolve("same.json")).contains("jdbc:"));

		execute(dataSource, "ALTER TABLE CUSTOMER ADD COLUMN NOTE VARCHAR(10)", "ALTER TABLE CUSTOMER ALTER COLUMN "
				+ "NAME SET DATA TYPE VARCHAR(50)");
		final CheckSchemaDriftCommand live = new CheckSchemaDriftCommand();
		live.setExpectedSchemaFile(expected);
		live.setDataSource(dataSource);
		live.setCloseDataSource(false);
		final SchemaDriftCommandException e = assertThrows(SchemaDriftCommandException.class, live::run);
		assertEquals(FailureKind.POLICY_FAILED, e.getFailureKind());
		final List<String> liveRules = e.getResult().findings().stream().map(f -> f.ruleId()).sorted().toList();
		assertEquals(List.of("DRIFT002", "DRIFT003"), liveRules);

		final CheckSchemaDriftCommand file = new CheckSchemaDriftCommand();
		file.setExpectedSchemaFile(expected);
		file.setActualSchemaFile(snapshot(dataSource, "actual.xml"));
		final SchemaDriftCommandException fromFile = assertThrows(SchemaDriftCommandException.class, file::run);
		assertEquals(liveRules, fromFile.getResult().findings().stream().map(f -> f.ruleId()).sorted().toList());
	}

	@Test
	void liveReadNeedsASchemaOrCatalog() throws Exception {
		final JDBCDataSource dataSource = database("CREATE TABLE T (ID INT)");
		final Table table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		final File file = dir.resolve("table.xml").toFile();
		table.writeXml(file);
		final CheckSchemaDriftCommand command = new CheckSchemaDriftCommand();
		command.setExpectedSchemaFile(file);
		command.setDataSource(dataSource);
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(SchemaDriftCommandException.class, command::run).getFailureKind());
	}
}
