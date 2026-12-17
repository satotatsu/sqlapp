/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.*

import org.gradle.api.Project
import org.junit.jupiter.api.Test

import com.sqlapp.data.db.datatype.DataType
import com.sqlapp.data.schemas.Catalog
import com.sqlapp.data.schemas.Column
import com.sqlapp.data.schemas.Schema
import com.sqlapp.data.schemas.Table

class CheckSchemaDriftTaskTest extends AbstractTaskTest {

	private File xml(String name, boolean extraColumn) {
		Catalog catalog = new Catalog("app")
		catalog.setProductName("PostgreSQL")
		catalog.setProductMajorVersion(16)
		Schema schema = new Schema("public")
		catalog.getSchemas().add(schema)
		Table table = new Table("customer")
		table.getColumns().add(new Column("id").setDataType(DataType.INT))
		if (extraColumn) {
			table.getColumns().add(new Column("note").setDataType(DataType.VARCHAR).setLength(10))
		}
		schema.getTables().add(table)
		File file = new File(testProjectDir, name)
		catalog.writeXml(file)
		return file
	}

	private CheckSchemaDriftTask task(Project project, String name, String threshold) {
		File expected = xml("expected.xml", false)
		File actual = xml("actual.xml", true)
		return project.tasks.register(name, CheckSchemaDriftTask) {
			expectedSchemaFile = expected
			actualSchemaFile = actual
			reportFile = new File(testProjectDir, "build/${name}.json")
			markdownReportFile = new File(testProjectDir, "build/${name}.md")
			if (threshold != null) {
				failOnSeverity = threshold
			}
		}.get()
	}

	@Test
	void sarifReportIsRelativeToTheRootProject() {
		Project project = createProject(testProjectDir)
		CheckSchemaDriftTask task = task(project, "sarif", null)
		task.sarifReportFile = new File(testProjectDir, "build/drift.sarif")
		assertEquals(testProjectDir.canonicalFile, task.sarifBaseDirectory.get().asFile.canonicalFile)
		task.exec()
		String sarif = new File(testProjectDir, "build/drift.sarif").text
		assertTrue(sarif.contains('"uri" : "expected.xml"'), sarif)
		assertTrue(sarif.contains('"ruleId" : "DRIFT002"'), sarif)
	}

	@Test
	void defaultPolicyPassesOnAWarning() {
		Project project = createProject(testProjectDir)
		task(project, "lenient", null).exec()
		assertTrue(new File(testProjectDir, "build/lenient.json").text.contains("DRIFT002"))
		assertTrue(new File(testProjectDir, "build/lenient.md").exists())
	}

	@Test
	void failedPolicyFailsTheTaskAfterWritingTheReports() {
		Project project = createProject(testProjectDir)
		CheckSchemaDriftTask task = task(project, "strict", "WARNING")
		def e = assertThrows(RuntimeException) { task.exec() }
		assertTrue(e.message.contains("policy failed"), e.message)
		assertTrue(new File(testProjectDir, "build/strict.json").exists())
	}

	@Test
	void registration() {
		Project project = createProject(testProjectDir)
		project.getPlugins().apply(DbPlugin.class)
		assertInstanceOf(CheckSchemaDriftTask, project.tasks.checkSchemaDrift)
	}
}
