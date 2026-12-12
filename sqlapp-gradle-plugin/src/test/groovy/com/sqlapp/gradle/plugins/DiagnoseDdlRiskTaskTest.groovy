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

class DiagnoseDdlRiskTaskTest extends AbstractTaskTest {

	private File xml(String name, boolean dropColumn) {
		Catalog catalog = new Catalog("app")
		catalog.setProductName("PostgreSQL")
		catalog.setProductMajorVersion(16)
		Schema schema = new Schema("public")
		catalog.getSchemas().add(schema)
		Table table = new Table("customer")
		table.getColumns().add(new Column("id").setDataType(DataType.INT))
		if (!dropColumn) {
			table.getColumns().add(new Column("legacy_code").setDataType(DataType.VARCHAR).setLength(10))
		}
		schema.getTables().add(table)
		File file = new File(testProjectDir, name)
		catalog.writeXml(file)
		return file
	}

	private DiagnoseDdlRiskTask task(Project project, String name, String threshold) {
		File before = xml("before.xml", false)
		File after = xml("after.xml", true)
		return project.tasks.register(name, DiagnoseDdlRiskTask) {
			beforeSchemaFile = before
			afterSchemaFile = after
			reportFile = new File(testProjectDir, "build/${name}.json")
			markdownReportFile = new File(testProjectDir, "build/${name}.md")
			if (threshold != null) {
				failOnSeverity = threshold
			}
		}.get()
	}

	@Test
	void failedPolicyFailsTheTaskAfterWritingTheReports() {
		Project project = createProject(testProjectDir)
		DiagnoseDdlRiskTask task = task(project, "strict", null)
		def e = assertThrows(RuntimeException) { task.exec() }
		assertTrue(e.message.contains("policy failed"), e.message)
		assertTrue(new File(testProjectDir, "build/strict.json").exists())
		assertTrue(new File(testProjectDir, "build/strict.md").exists())
	}

	@Test
	void thresholdNoneAndRegistration() {
		Project project = createProject(testProjectDir)
		task(project, "lenient", "NONE").exec()
		assertTrue(new File(testProjectDir, "build/lenient.json").text.contains("DDL002"))
		project.getPlugins().apply(DbPlugin.class)
		assertInstanceOf(DiagnoseDdlRiskTask, project.tasks.diagnoseDdlRisk)
	}

	private File hsqlXml(String name, boolean notNull) {
		Catalog catalog = new Catalog("PUBLIC")
		catalog.setProductName("HSQL Database Engine")
		catalog.setProductMajorVersion(2)
		catalog.setProductMinorVersion(7)
		Schema schema = new Schema("PUBLIC")
		catalog.getSchemas().add(schema)
		Table table = new Table("CUSTOMER")
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true))
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(20).setNotNull(notNull))
		schema.getTables().add(table)
		File file = new File(testProjectDir, name)
		catalog.writeXml(file)
		return file
	}

	@Test
	void liveDataChecksUseTheDataSourceAndNeverAreUpToDate() {
		String url = "jdbc:hsqldb:mem:ddlrisktask" + UUID.randomUUID().toString().replace("-", "")
		java.sql.Connection connection = java.sql.DriverManager.getConnection(url, "SA", "")
		try {
			connection.createStatement().execute("CREATE TABLE CUSTOMER (ID INT NOT NULL, NAME VARCHAR(20))")
			connection.createStatement().execute("INSERT INTO CUSTOMER VALUES (1, NULL)")
			Project project = createProject(testProjectDir)
			File before = hsqlXml("live-before.xml", false)
			File after = hsqlXml("live-after.xml", true)
			DiagnoseDdlRiskTask task = project.tasks.register("live", DiagnoseDdlRiskTask) {
				beforeSchemaFile = before
				afterSchemaFile = after
				reportFile = new File(testProjectDir, "build/live.json")
				liveDataEnabled = true
				liveDataQueryTimeoutSeconds = 30
				dataSource {
					driverClassName="org.hsqldb.jdbc.JDBCDriver"
					jdbcUrl=url
					username="SA"
					password=""
				}
			}.get()
			assertFalse(task.getOutputs().getUpToDateSpec().isSatisfiedBy(task))
			def e = assertThrows(RuntimeException) { task.exec() }
			assertTrue(e.message.contains("live-data"), e.message)
			String json = new File(testProjectDir, "build/live.json").text
			assertTrue(json.contains("\"NULL_COUNT\""), json)
			assertTrue(json.contains("\"performed\" : true") || json.contains("\"performed\":true"), json)
		} finally {
			connection.createStatement().execute("SHUTDOWN")
			connection.close()
		}
	}
}
