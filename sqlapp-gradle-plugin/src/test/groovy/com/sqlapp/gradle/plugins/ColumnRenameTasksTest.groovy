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

class ColumnRenameTasksTest extends AbstractTaskTest {

	private File xml(String name, String column) {
		Catalog catalog = new Catalog("PUBLIC")
		catalog.setProductName("HSQL Database Engine")
		catalog.setProductMajorVersion(2)
		catalog.setProductMinorVersion(7)
		Schema schema = new Schema("PUBLIC")
		catalog.getSchemas().add(schema)
		Table table = new Table("CUSTOMERS")
		table.getColumns().add(new Column("ID").setDataType(DataType.INT))
		table.getColumns().add(new Column(column).setDataType(DataType.VARCHAR).setLength(20))
		schema.getTables().add(table)
		File file = new File(testProjectDir, name)
		catalog.writeXml(file)
		return file
	}

	private File renames() {
		File file = new File(testProjectDir, "renames.yaml")
		file.text = """formatVersion: 1
columns:
  - table: {catalog: PUBLIC, schema: PUBLIC, name: CUSTOMERS}
    from: FAX_NUMBER
    to: FAX
"""
		return file
	}

	@Test
	void generateDiffSqlRenamesDeclaredColumnsForwardAndForVersionDown() {
		File before = xml("before.xml", "FAX_NUMBER")
		File after = xml("after.xml", "FAX")
		File declarations = renames()
		Project project = createProject(testProjectDir)
		File output = new File(testProjectDir, "build/diff.sql")
		project.tasks.register("generateDiffSql", GenerateDiffSqlTask) {
			originalFile = before
			targetFile = after
			outputAsMultiFiles = false
			withVersionDown = true
			outputDirectory = output
			columnRenameDetection = "EXPLICIT"
			columnRenamesFile = declarations
		}.get().exec()
		String sql = output.text.toUpperCase()
		assertFalse(sql.contains("DROP"), sql)
		assertTrue(sql.indexOf("FAX_NUMBER") < sql.lastIndexOf("FAX_NUMBER"), sql)
		assertEquals(2, sql.split("RENAME", -1).length - 1, sql)
	}

	@Test
	void declarationsWithoutExplicitFailTheTasks() {
		File before = xml("before.xml", "FAX_NUMBER")
		File after = xml("after.xml", "FAX")
		File declarations = renames()
		Project project = createProject(testProjectDir)
		def diff = project.tasks.register("diffSchemaXml", DiffSchemaXmlTask) {
			originalFile = before
			targetFile = after
			columnRenamesFile = declarations
		}.get()
		def e = assertThrows(RuntimeException) { diff.exec() }
		assertTrue(e.message.contains("EXPLICIT"), e.message)
		project.tasks.register("diffExplicit", DiffSchemaXmlTask) {
			originalFile = before
			targetFile = after
			columnRenameDetection = "explicit"
			columnRenamesFile = declarations
		}.get().exec()
	}

	private File tableXml(String column) {
		Table table = new Table("CUSTOMERS")
		table.setCatalogName("PUBLIC")
		table.setSchemaName("PUBLIC")
		table.getColumns().add(new Column("ID").setDataType(DataType.INT))
		table.getColumns().add(new Column(column).setDataType(DataType.VARCHAR).setLength(20))
		File directory = new File(testProjectDir, "synchronize")
		directory.mkdirs()
		table.writeXml(new File(directory, "customers.xml"))
		return directory
	}

	private String synchronizeSchema(Project project, String name, File directory, String detection, File declarations) {
		String jdbcUrl = "jdbc:hsqldb:mem:" + UUID.randomUUID()
		java.sql.DriverManager.getConnection(jdbcUrl, "SA", "").withCloseable { connection ->
			connection.createStatement().execute("CREATE TABLE CUSTOMERS (ID INTEGER, FAX_NUMBER VARCHAR(20))")
		}
		def task = project.tasks.register(name, SynchronizeSchemaTask) {
			delegate.directory = directory
			includes.add("*.xml")
			dataSource {
				driverClassName = "org.hsqldb.jdbc.JDBCDriver"
				delegate.jdbcUrl = jdbcUrl
				username = "SA"
				password = ""
			}
			if (detection != null) {
				columnRenameDetection = detection
			}
			columnRenamesFile = declarations
		}.get()
		PrintStream out = System.out
		ByteArrayOutputStream buffer = new ByteArrayOutputStream()
		System.setOut(new PrintStream(buffer, true, "UTF-8"))
		try {
			task.exec()
		} finally {
			System.setOut(out)
		}
		return buffer.toString("UTF-8").toUpperCase()
	}

	@Test
	void synchronizeSchemaRenamesDeclaredColumns() {
		File directory = tableXml("FAX")
		Project project = createProject(testProjectDir)
		String sql = synchronizeSchema(project, "synchronizeSchema", directory, "EXPLICIT", renames())
		assertTrue(sql.contains("RENAME"), sql)
		assertFalse(sql.contains("DROP COLUMN"), sql)
	}

	@Test
	void synchronizeSchemaRejectsDeclarationsWithoutExplicit() {
		File directory = tableXml("FAX")
		Project project = createProject(testProjectDir)
		def e = assertThrows(RuntimeException) {
			synchronizeSchema(project, "synchronizeSchema", directory, null, renames())
		}
		String messages = ""
		for (Throwable t = e; t != null; t = t.cause) {
			messages += t.message + "\n"
		}
		assertTrue(messages.contains("EXPLICIT"), messages)
	}
}
