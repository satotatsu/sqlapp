/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.DiagnosticTarget;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SarifReportTest {
	@TempDir
	Path dir;

	private File xml(final String name, final Consumer<Table> customizer) throws Exception {
		final Catalog catalog = new Catalog("app");
		catalog.setProductName("PostgreSQL");
		catalog.setProductMajorVersion(16);
		final Schema schema = new Schema("public");
		catalog.getSchemas().add(schema);
		final Table other = new Table("audit");
		other.getColumns().add(new Column("id").setDataType(DataType.INT));
		schema.getTables().add(other);
		final Table table = new Table("customer");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("legacy_code").setDataType(DataType.VARCHAR).setLength(10));
		table.getColumns().add(new Column("status").setDataType(DataType.INT).setDefaultValue("0"));
		table.getConstraints().add(new UniqueConstraint("uk_customer_code", table.getColumns().get("legacy_code")));
		schema.getTables().add(table);
		customizer.accept(table);
		final File file = dir.resolve(name).toFile();
		file.getParentFile().mkdirs();
		catalog.writeXml(file);
		return file;
	}

	private static int lineOf(final File file, final String text) throws Exception {
		final List<String> lines = Files.readAllLines(file.toPath());
		for (int i = 0; i < lines.size(); i++) {
			if (lines.get(i).contains(text)) {
				return i + 1;
			}
		}
		throw new AssertionError(text + " not in " + file);
	}

	private static JsonNode read(final Path file) throws Exception {
		return JsonMapper.builder().build().readTree(Files.readString(file));
	}

	private File write(final String name, final String text) throws Exception {
		final File file = dir.resolve(name).toFile();
		Files.writeString(file.toPath(), text, StandardCharsets.UTF_8);
		return file;
	}

	@Test
	void policyFailureWritesSarifPointingToTheAfterSchema() throws Exception {
		final File after = xml("schema/after.xml", t -> {
			t.getConstraints().remove("uk_customer_code");
			t.getColumns().remove("legacy_code");
		});
		final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
		command.setBeforeSchemaFile(xml("schema/before.xml", t -> {
		}));
		command.setAfterSchemaFile(after);
		command.setSarifReportFile(dir.resolve("out/ddl-risk.sarif").toFile());
		command.setSarifBaseDirectory(dir.toFile());
		assertEquals(FailureKind.POLICY_FAILED,
				assertThrows(DdlRiskCommandException.class, command::run).getFailureKind());

		final JsonNode sarif = read(dir.resolve("out/ddl-risk.sarif"));
		assertEquals("2.1.0", sarif.get("version").asString());
		final JsonNode run = sarif.get("runs").get(0);
		assertEquals("sqlapp", run.get("tool").get("driver").get("name").asString());
		assertEquals("sqlapp/ddl-risk/", run.get("automationDetails").get("id").asString());
		assertEquals(dir.toUri().toString(), run.get("originalUriBaseIds").get("SRCROOT").get("uri").asString());
		assertFalse(run.get("invocations").get(0).get("properties").get("policyPassed").asBoolean());
		assertTrue(run.get("invocations").get(0).get("executionSuccessful").asBoolean());

		JsonNode drop = null;
		for (final JsonNode result : run.get("results")) {
			final String name = result.get("locations").get(0).get("logicalLocations").get(0)
					.get("fullyQualifiedName").asString();
			if (name.endsWith("customer.legacy_code") && "error".equals(result.get("level").asString())) {
				drop = result;
			}
		}
		assertTrue(drop != null, run.get("results").toString());
		final JsonNode rule = run.get("tool").get("driver").get("rules").get(drop.get("ruleIndex").asInt());
		assertEquals(drop.get("ruleId").asString(), rule.get("id").asString());
		final JsonNode physical = drop.get("locations").get(0).get("physicalLocation");
		assertEquals("schema/after.xml", physical.get("artifactLocation").get("uri").asString());
		assertEquals("SRCROOT", physical.get("artifactLocation").get("uriBaseId").asString());
		// The dropped column is not in the after schema: its table is shown.
		assertEquals(lineOf(after, "<table name=\"customer\""), physical.get("region").get("startLine").asInt());
		assertEquals("column", drop.get("locations").get(0).get("logicalLocations").get(0).get("kind").asString());
		assertTrue(drop.get("message").get("text").asString().startsWith("COLUMN "));
		assertTrue(drop.get("partialFingerprints").get(SarifReport.FINGERPRINT_KEY).asString().startsWith("sha256:"));
		assertNull(drop.get("suppressions"));
	}

	@Test
	void configurationFileWithSuppressionAndIndeterminateDrift() throws Exception {
		final File expected = xml("expected.xml", t -> {
		});
		xml("actual.xml", t -> {
			t.getColumns().remove("legacy_code");
			t.getConstraints().remove("uk_customer_code");
			t.getColumns().get("status").setDefaultValue("'0'::integer");
		});
		final File config = write("drift.yaml", """
				expectedSchemaFile: expected.xml
				actualSchemaFile: actual.xml
				sarifReportFile: reports/drift.sarif
				policy:
				  failOnIndeterminate: true
				  suppressions:
				    - id: legacy-code
				      ruleId: DRIFT001
				      target: {catalog: app, schema: public, type: COLUMN, parent: customer, name: legacy_code}
				      reason: Removed by the next release
				""");
		final CheckSchemaDriftCommand command = new CheckSchemaDriftCommand();
		command.setConfigFile(config);
		command.setSarifBaseDirectory(dir.toFile());
		final SchemaDriftCommandException e = assertThrows(SchemaDriftCommandException.class, command::run);
		assertEquals(FailureKind.POLICY_FAILED, e.getFailureKind(), e.getMessage());

		final JsonNode run = read(dir.resolve("reports/drift.sarif")).get("runs").get(0);
		assertEquals("sqlapp/schema-drift/", run.get("automationDetails").get("id").asString());
		int suppressed = 0;
		int indeterminate = 0;
		for (final JsonNode result : run.get("results")) {
			assertEquals("expected.xml", result.get("locations").get(0).get("physicalLocation")
					.get("artifactLocation").get("uri").asString());
			if (result.get("suppressions") != null) {
				suppressed++;
				assertEquals("accepted", result.get("suppressions").get(0).get("status").asString());
				assertEquals("Removed by the next release",
						result.get("suppressions").get(0).get("justification").asString());
			}
			if ("INDETERMINATE".equals(result.get("properties").get("outcome").asString())) {
				indeterminate++;
				// The policy fails on indeterminate outcomes, so the alert is an error.
				assertEquals("error", result.get("level").asString());
				assertTrue(result.get("message").get("text").asString().contains("Could not decide"));
				assertEquals(lineOf(expected, "<column name=\"status\""), result.get("locations").get(0)
						.get("physicalLocation").get("region").get("startLine").asInt());
			}
		}
		assertTrue(suppressed >= 1, run.get("results").toString());
		assertEquals(1, indeterminate, run.get("results").toString());
	}

	@Test
	void sarifFileMustNotBeAnInputOrAnotherReport() throws Exception {
		final File before = xml("before.xml", t -> {
		});
		final File after = xml("after.xml", t -> {
		});
		final DiagnoseDdlRiskCommand sameAsReport = new DiagnoseDdlRiskCommand();
		sameAsReport.setBeforeSchemaFile(before);
		sameAsReport.setAfterSchemaFile(after);
		sameAsReport.setReportFile(dir.resolve("out/report").toFile());
		sameAsReport.setSarifReportFile(dir.resolve("out/report").toFile());
		final DdlRiskCommandException same = assertThrows(DdlRiskCommandException.class, sameAsReport::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, same.getFailureKind());
		assertTrue(same.getMessage().contains("reportFile and sarifReportFile must differ"), same.getMessage());

		final CheckSchemaDriftCommand input = new CheckSchemaDriftCommand();
		input.setExpectedSchemaFile(before);
		input.setActualSchemaFile(after);
		input.setSarifReportFile(after);
		final SchemaDriftCommandException e = assertThrows(SchemaDriftCommandException.class, input::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, e.getFailureKind());
		assertTrue(e.getMessage().contains("sarifReportFile must not be an input file"), e.getMessage());

		final DiagnoseDdlRiskCommand withConfig = new DiagnoseDdlRiskCommand();
		withConfig.setConfigFile(write("ddl.yaml", "beforeSchemaFile: before.xml\nafterSchemaFile: after.xml\n"));
		withConfig.setSarifReportFile(dir.resolve("x.sarif").toFile());
		assertTrue(assertThrows(DdlRiskCommandException.class, withConfig::run).getMessage()
				.contains("sarifReportFile"));
	}

	@Test
	void locatorFindsObjectsAndFallsBack() throws Exception {
		final File file = xml("schema.xml", t -> {
		});
		final SarifReport.SchemaXmlLocator locator = SarifReport.SchemaXmlLocator.read(file);
		final int table = lineOf(file, "<table name=\"customer\"");
		assertEquals(table, locator.line(new DiagnosticTarget("app", "public", "TABLE", null, "customer")));
		assertEquals(lineOf(file, "<column name=\"status\""),
				locator.line(new DiagnosticTarget("app", "public", "COLUMN", "customer", "status")));
		assertEquals(lineOf(file, "name=\"uk_customer_code\""),
				locator.line(new DiagnosticTarget("app", "public", "UNIQUE", "customer", "uk_customer_code")));
		// The column of the other table with the same name is not taken.
		assertNotEquals(locator.line(new DiagnosticTarget("app", "public", "COLUMN", "audit", "id")),
				locator.line(new DiagnosticTarget("app", "public", "COLUMN", "customer", "id")));
		assertEquals(table, locator.line(new DiagnosticTarget("app", "public", "COLUMN", "customer", "missing")));
		assertEquals(lineOf(file, "<schema name=\"public\""),
				locator.line(new DiagnosticTarget("app", "public", "TABLE", null, "missing")));
		assertEquals(1, SarifReport.SchemaXmlLocator.read(dir.resolve("none.xml").toFile())
				.line(new DiagnosticTarget(null, null, "TABLE", null, "customer")));
	}

	@Test
	void artifactOutsideTheBaseIsAnAbsoluteUri() throws Exception {
		final File file = dir.resolve("a b/schema.xml").toFile();
		final Map<String, Object> inside = SarifReport.artifactLocation(file, dir.toFile());
		assertEquals("a%20b/schema.xml", inside.get("uri"));
		assertEquals(SarifReport.BASE_ID, inside.get("uriBaseId"));
		final Map<String, Object> outside = SarifReport.artifactLocation(file, dir.resolve("other").toFile());
		assertEquals(file.toPath().toUri().toString(), outside.get("uri"));
		assertNull(outside.get("uriBaseId"));
	}

	@Test
	void severitiesMapToSarifLevels() {
		assertEquals("error", SarifReport.level(DiagnosticSeverity.ERROR));
		assertEquals("warning", SarifReport.level(DiagnosticSeverity.WARNING));
		assertEquals("note", SarifReport.level(DiagnosticSeverity.INFO));
		final DiagnosticTarget target = new DiagnosticTarget("app", "public", "COLUMN", "customer", "code");
		assertEquals(SarifReport.fingerprint("DDL001", target), SarifReport.fingerprint("DDL001", target));
		assertNotEquals(SarifReport.fingerprint("DDL001", target), SarifReport.fingerprint("DDL002", target));
	}
}
