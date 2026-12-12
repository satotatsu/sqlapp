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
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.diagnostics.SeverityThreshold;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

import tools.jackson.dataformat.yaml.YAMLMapper;

class DiagnoseDdlRiskCommandTest {
	@TempDir
	Path dir;

	private File xml(final String name, final boolean product, final Consumer<Table> customizer) throws Exception {
		final Catalog catalog = new Catalog("app");
		if (product) {
			catalog.setProductName("PostgreSQL");
			catalog.setProductMajorVersion(16);
		}
		final Schema schema = new Schema("public");
		catalog.getSchemas().add(schema);
		final Table table = new Table("customer");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("legacy_code").setDataType(DataType.VARCHAR).setLength(10));
		schema.getTables().add(table);
		customizer.accept(table);
		final File file = dir.resolve(name).toFile();
		catalog.writeXml(file);
		return file;
	}

	private File before() throws Exception {
		return xml("before.xml", true, t -> {
		});
	}

	private File dropColumn() throws Exception {
		return xml("after.xml", true, t -> t.getColumns().remove("legacy_code"));
	}

	private File write(final String name, final String text) throws Exception {
		final File file = dir.resolve(name).toFile();
		Files.writeString(file.toPath(), text, StandardCharsets.UTF_8);
		return file;
	}

	@Test
	void policyFailureWritesReportsBeforeFailing() throws Exception {
		final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
		command.setBeforeSchemaFile(before());
		command.setAfterSchemaFile(dropColumn());
		command.setReportFile(dir.resolve("out/report.json").toFile());
		command.setMarkdownReportFile(dir.resolve("out/report.md").toFile());
		final DdlRiskCommandException e = assertThrows(DdlRiskCommandException.class, command::run);
		assertEquals(FailureKind.POLICY_FAILED, e.getFailureKind());
		assertNotNull(e.getResult());
		final String json = Files.readString(dir.resolve("out/report.json"));
		final Map<String, Object> report = DdlRiskReport.read(json);
		assertEquals(false, report.get("policyPassed"));
		assertEquals("POLICY_FAILED", ((Map<?, ?>) report.get("execution")).get("failureKind"));
		assertEquals("COMPLETED", ((Map<?, ?>) report.get("execution")).get("status"));
		final String markdown = Files.readString(dir.resolve("out/report.md"));
		assertTrue(markdown.contains("not a safety guarantee"));
		assertTrue(markdown.contains("legacy\\_code"), markdown);
		assertTrue(markdown.contains("reason: \"\""));
	}

	@Test
	void suppressionSnippetRoundTripsAndNeedsAReason() throws Exception {
		final DiagnoseDdlRiskCommand first = new DiagnoseDdlRiskCommand();
		first.setBeforeSchemaFile(before());
		first.setAfterSchemaFile(dropColumn());
		first.setFailOnSeverity("NONE");
		first.run();
		final Map<String, Object> report = DdlRiskReport
				.read(DdlRiskReport.toJson(first.getResult(), DdlRiskReport.Inputs.NONE, java.time.Instant.EPOCH));
		final String snippet = (String) ((Map<?, ?>) ((List<?>) report.get("findings")).getFirst())
				.get("suppressionSnippet");
		final String indented = snippet.replaceAll("(?m)^", "  ");
		final File unfilled = write("unfilled.yaml", "suppressions:\n" + indented);
		final DiagnoseDdlRiskCommand withoutReason = new DiagnoseDdlRiskCommand();
		withoutReason.setBeforeSchemaFile(before());
		withoutReason.setAfterSchemaFile(dropColumn());
		withoutReason.setPolicyFile(unfilled);
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(DdlRiskCommandException.class, withoutReason::run).getFailureKind());
		final File filled = write("filled.yaml",
				"suppressions:\n" + indented.replace("reason: \"\"", "reason: \"Retention period ended\""));
		final DiagnoseDdlRiskCommand withReason = new DiagnoseDdlRiskCommand();
		withReason.setBeforeSchemaFile(before());
		withReason.setAfterSchemaFile(dropColumn());
		withReason.setPolicyFile(filled);
		withReason.run();
		assertTrue(withReason.getResult().policyPassed());
		assertEquals(1, withReason.getResult().summary().suppressedFindings());
		assertEquals("customer", new YAMLMapper().readTree(snippet).get(0).get("target").get("parent").asString());
		assertTrue(new YAMLMapper().readTree(snippet).get(0).get("target").get("catalog").isString());
	}

	@Test
	void configurationFileResolvesRelativePaths() throws Exception {
		before();
		dropColumn();
		final File config = write("ddl-risk.yaml", """
				beforeSchemaFile: before.xml
				afterSchemaFile: after.xml
				reportFile: reports/ddl-risk.json
				policy:
				  failOnSeverity: NONE
				  ruleSeverities:
				    DDL002: WARNING
				""");
		final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
		command.setConfigFile(config);
		command.run();
		assertTrue(Files.exists(dir.resolve("reports/ddl-risk.json")));
		assertEquals("WARNING", command.getResult().findings().getFirst().effectiveSeverity().name());
		assertEquals(SeverityThreshold.NONE, command.getResult().policy().failOnSeverity());
	}

	@Test
	void invalidConfigurationsAreConfigurationErrors() throws Exception {
		before();
		dropColumn();
		for (final String yaml : List.of("beforeSchemaFile: before.xml\nafterSchemaFile: after.xml\nunknown: 1\n",
				"beforeSchemaFile: before.xml\n",
				"beforeSchemaFile: before.xml\nafterSchemaFile: after.xml\npolicy:\n  failOnSeverity: FATAL\n",
				"beforeSchemaFile: before.xml\nafterSchemaFile: after.xml\npolicy:\n  ruleSeverities:\n    DDL999: ERROR\n",
				"beforeSchemaFile: before.xml\nafterSchemaFile: after.xml\nreportFile: after.xml\n")) {
			final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
			command.setConfigFile(write("bad.yaml", yaml));
			assertEquals(FailureKind.CONFIGURATION_ERROR,
					assertThrows(DdlRiskCommandException.class, command::run).getFailureKind(), yaml);
		}
		final DiagnoseDdlRiskCommand both = new DiagnoseDdlRiskCommand();
		both.setConfigFile(write("ok.yaml", "beforeSchemaFile: before.xml\nafterSchemaFile: after.xml\n"));
		both.setBeforeSchemaFile(before());
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(DdlRiskCommandException.class, both::run).getFailureKind());
	}

	@Test
	void missingProductIsAConfigurationErrorAndCanBeSet() throws Exception {
		final File before = xml("plain-before.xml", false, t -> {
		});
		final File after = xml("plain-after.xml", false, t -> {
		});
		final DiagnoseDdlRiskCommand missing = new DiagnoseDdlRiskCommand();
		missing.setBeforeSchemaFile(before);
		missing.setAfterSchemaFile(after);
		missing.setReportFile(dir.resolve("failure.json").toFile());
		final DdlRiskCommandException e = assertThrows(DdlRiskCommandException.class, missing::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, e.getFailureKind());
		assertTrue(e.getMessage().contains("databaseProduct"), e.getMessage());
		final Map<String, Object> failure = DdlRiskReport.read(Files.readString(dir.resolve("failure.json")));
		assertEquals("FAILED", ((Map<?, ?>) failure.get("execution")).get("status"));
		assertEquals("CONFIGURATION_ERROR", ((Map<?, ?>) failure.get("execution")).get("failureKind"));
		final DiagnoseDdlRiskCommand explicit = new DiagnoseDdlRiskCommand();
		explicit.setBeforeSchemaFile(before);
		explicit.setAfterSchemaFile(after);
		explicit.setDatabaseProduct("PostgreSQL");
		explicit.setDatabaseVersion("16");
		explicit.run();
		assertTrue(explicit.getResult().changes().isEmpty());
	}

	@Test
	void brokenXmlIsAnInputError() throws Exception {
		final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
		command.setBeforeSchemaFile(write("broken.xml", "<catalog"));
		command.setAfterSchemaFile(before());
		final FailureKind kind = assertThrows(DdlRiskCommandException.class, command::run).getFailureKind();
		assertTrue(kind == FailureKind.INPUT_ERROR, kind::toString);
	}

	@Test
	void reportFingerprintDetectsChangesButNotFormatting() throws Exception {
		final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
		command.setBeforeSchemaFile(before());
		command.setAfterSchemaFile(dropColumn());
		command.setFailOnSeverity("NONE");
		command.run();
		final String json = DdlRiskReport.toJson(command.getResult(), DdlRiskReport.Inputs.NONE,
				java.time.Instant.EPOCH);
		DdlRiskReport.read(json.replace("\n", " "));
		assertThrows(IllegalArgumentException.class,
				() -> DdlRiskReport.read(json.replace("\"DDL002\"", "\"DDL001\"")));
		assertThrows(IllegalArgumentException.class,
				() -> DdlRiskReport.read(json.replace("\"formatVersion\" : 1", "\"formatVersion\" : 2")));
		assertFalse(command.getResult().policy() == DiagnosticPolicy.DEFAULT);
	}

	@Test
	void columnRenameDetectionFollowsTheSqlGenerationSetting() throws Exception {
		final File before = before();
		final File after = xml("renamed.xml", true, t -> t.getColumns().get("legacy_code").setName("code"));
		final DiagnoseDdlRiskCommand byDefault = new DiagnoseDdlRiskCommand();
		byDefault.setBeforeSchemaFile(before);
		byDefault.setAfterSchemaFile(after);
		byDefault.setFailOnSeverity("NONE");
		byDefault.run();
		assertEquals("DDL002", byDefault.getResult().findings().getFirst().ruleId());
		final DiagnoseDdlRiskCommand inferred = new DiagnoseDdlRiskCommand();
		inferred.setBeforeSchemaFile(before);
		inferred.setAfterSchemaFile(after);
		inferred.setColumnRenameDetection("INFER");
		inferred.run();
		assertEquals("RENAME_COLUMN", inferred.getResult().changes().getFirst().kind().name());
		final DiagnoseDdlRiskCommand invalid = new DiagnoseDdlRiskCommand();
		invalid.setBeforeSchemaFile(before);
		invalid.setAfterSchemaFile(after);
		invalid.setColumnRenameDetection("GUESS");
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(DdlRiskCommandException.class, invalid::run).getFailureKind());
	}

	@Test
	void declaredRenamesMatchTheGeneratedSqlAndAreRecordedAsInputs() throws Exception {
		final File before = before();
		final File after = xml("renamed.xml", true, t -> t.getColumns().get("legacy_code").setName("code"));
		final File renames = write("renames.yaml", """
				formatVersion: 1
				columns:
				  - table: {catalog: app, schema: public, name: customer}
				    from: legacy_code
				    to: code
				    note: Shorter name
				  - table: {catalog: app, schema: public, name: customer}
				    from: gone
				    to: other
				""");
		final File report = dir.resolve("report.json").toFile();
		final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
		command.setBeforeSchemaFile(before);
		command.setAfterSchemaFile(after);
		command.setColumnRenameDetection("EXPLICIT");
		command.setColumnRenamesFile(renames);
		command.setReportFile(report);
		command.run();
		assertEquals(List.of("RENAME_COLUMN"),
				command.getResult().changes().stream().map(change -> change.kind().name()).toList());
		assertTrue(command.getResult().findings().isEmpty());
		assertEquals(List.of("CONFIG_RENAME_UNUSED"),
				command.getResult().configurationDiagnostics().stream().map(d -> d.code()).toList());
		final Map<String, Object> json = DdlRiskReport.read(Files.readString(report.toPath()));
		final Map<?, ?> inputs = (Map<?, ?>) json.get("inputs");
		final Map<?, ?> renameInput = (Map<?, ?>) inputs.get("columnRenamesFile");
		assertEquals(renames.getAbsolutePath(), renameInput.get("path"));
		assertTrue(((String) renameInput.get("sha256")).startsWith("sha256:"));
		assertEquals("DECLARED", ((Map<?, ?>) ((List<?>) json.get("changes")).getFirst()).get("renameSource"));

		final com.sqlapp.data.db.command.GenerateDiffSqlCommand sql = new com.sqlapp.data.db.command.GenerateDiffSqlCommand();
		sql.setOriginal(com.sqlapp.data.schemas.SchemaUtils.readXml(before));
		sql.setTarget(com.sqlapp.data.schemas.SchemaUtils.readXml(after));
		sql.setColumnRenameDetection(com.sqlapp.data.schemas.ColumnRenameDetection.EXPLICIT);
		sql.setColumnRenamesFile(renames);
		sql.run();
		final String text = String.join("\n", sql.getSqlOperations().stream().map(op -> op.getSqlText()).toList())
				.toUpperCase(java.util.Locale.ROOT);
		assertTrue(text.contains("RENAME"), text);
		assertFalse(text.contains("DROP"), text);
		assertEquals(1, sql.getColumnRenameCheck().warnings().size());
	}

	@Test
	void renameDeclarationErrorsAreConfigurationErrors() throws Exception {
		final File before = before();
		final File after = xml("renamed.xml", true, t -> t.getColumns().get("legacy_code").setName("code"));
		final File renames = write("renames.yaml", """
				formatVersion: 1
				columns:
				  - table: {catalog: app, schema: public, name: customer}
				    from: legacy_code
				    to: code
				""");
		final DiagnoseDdlRiskCommand withoutExplicit = new DiagnoseDdlRiskCommand();
		withoutExplicit.setBeforeSchemaFile(before);
		withoutExplicit.setAfterSchemaFile(after);
		withoutExplicit.setColumnRenamesFile(renames);
		final DdlRiskCommandException mode = assertThrows(DdlRiskCommandException.class, withoutExplicit::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, mode.getFailureKind());
		assertTrue(mode.getMessage().contains("EXPLICIT"), mode.getMessage());
		final DiagnoseDdlRiskCommand contradiction = new DiagnoseDdlRiskCommand();
		contradiction.setBeforeSchemaFile(before);
		contradiction.setAfterSchemaFile(before);
		contradiction.setColumnRenameDetection("EXPLICIT");
		contradiction.setColumnRenamesFile(renames);
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(DdlRiskCommandException.class, contradiction::run).getFailureKind());
		final DiagnoseDdlRiskCommand missing = new DiagnoseDdlRiskCommand();
		missing.setBeforeSchemaFile(before);
		missing.setAfterSchemaFile(after);
		missing.setColumnRenameDetection("EXPLICIT");
		missing.setColumnRenamesFile(dir.resolve("missing.yaml").toFile());
		assertEquals(FailureKind.INPUT_ERROR,
				assertThrows(DdlRiskCommandException.class, missing::run).getFailureKind());
	}

	@Test
	void markdownEscapesIdentifiers() {
		assertEquals("a\\_b \\| &lt;x&gt; \\`c\\`", DdlRiskReport.escape("a_b | <x> `c`"));
		assertEquals("\"a\\\"b\"", DdlRiskReport.quote("a\"b"));
		assertEquals("null", DdlRiskReport.quote(null));
	}
}
