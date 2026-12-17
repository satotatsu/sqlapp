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

class RehearseDdlTaskTest extends AbstractTaskTest {

	private File xml(String name, boolean email) {
		Catalog catalog = new Catalog("PUBLIC")
		catalog.setProductName("HSQL Database Engine")
		catalog.setProductMajorVersion(2)
		Schema schema = new Schema("PUBLIC")
		catalog.getSchemas().add(schema)
		Table table = new Table("CUSTOMER")
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true))
		if (email) {
			table.getColumns().add(new Column("EMAIL").setDataType(DataType.VARCHAR).setLength(200))
		}
		schema.getTables().add(table)
		File file = new File(testProjectDir, name)
		catalog.writeXml(file)
		return file
	}

	@Test
	void rehearsesOnAnInMemoryDatabase() {
		String url = "jdbc:hsqldb:mem:rehearsaltask" + UUID.randomUUID().toString().replace("-", "")
		java.sql.Connection connection = java.sql.DriverManager.getConnection(url, "SA", "")
		try {
			Project project = createProject(testProjectDir)
			File before = xml("rehearsal-before.xml", false)
			File after = xml("rehearsal-after.xml", true)
			RehearseDdlTask task = project.tasks.register("rehearse", RehearseDdlTask) {
				beforeSchemaFile = before
				afterSchemaFile = after
				rehearsalEnabled = true
				reportFile = new File(testProjectDir, "build/rehearsal.json")
				dataSource {
					driverClassName="org.hsqldb.jdbc.JDBCDriver"
					jdbcUrl=url
					username="SA"
					password=""
				}
			}.get()
			assertFalse(task.getOutputs().getUpToDateSpec().isSatisfiedBy(task))
			task.exec()
			String json = new File(testProjectDir, "build/rehearsal.json").text
			assertTrue(json.contains("\"PASSED\""), json)
			assertFalse(json.contains(url), json)
		} finally {
			connection.createStatement().execute("SHUTDOWN")
			connection.close()
		}
	}

	@Test
	void registration() {
		Project project = createProject(testProjectDir)
		project.getPlugins().apply(DbPlugin.class)
		assertInstanceOf(RehearseDdlTask, project.tasks.rehearseDdl)
	}
}
