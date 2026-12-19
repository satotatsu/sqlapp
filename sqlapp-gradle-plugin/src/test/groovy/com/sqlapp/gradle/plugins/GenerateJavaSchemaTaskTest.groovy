/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.*

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import com.sqlapp.data.schemas.Catalog
import com.sqlapp.jdbc.client.DbTable

/** Compiles the project's own classes in a real build, then reads them. */
class GenerateJavaSchemaTaskTest {
	@TempDir
	File testProjectDir

	private static String jar(Class<?> type) {
		return "'" + new File(type.protectionDomain.codeSource.location.toURI()).path.replace('\\', '/') + "'"
	}

	private void source(String columns) {
		File java = new File(testProjectDir, 'src/main/java/example/Customer.java')
		java.parentFile.mkdirs()
		java.text = """package example;
import com.sqlapp.jdbc.client.*;
@DbTable("CUSTOMER")
public record Customer(@DbId int id, ${columns}) {}
"""
	}

	private GradleRunner runner() {
		return GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath()
				.withArguments('generateJavaSchema', '--configuration-cache', '--offline', '--stacktrace')
	}

	@Test
	void compilesTheProjectClassesAndTracksThem() {
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'java-schema'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'java'; id 'com.sqlapp.db' }
dependencies { implementation files(${jar(DbTable)}, ${jar(Catalog)}) }
generateJavaSchema {
    classNames = ['example.Customer']
    databaseProduct = 'HSQL Database Engine'
    databaseVersion = '2.7'
    nameCase = 'UPPER'
    runtimeClasspath.from(files(${jar(Class.forName('com.sqlapp.data.db.dialect.hsql.Hsql'))}))
}
"""
		source('@DbColumn(length = 20) String name')
		def first = runner().build()
		assertEquals(TaskOutcome.SUCCESS, first.task(':compileJava').outcome)
		assertEquals(TaskOutcome.SUCCESS, first.task(':generateJavaSchema').outcome)
		File output = new File(testProjectDir, 'build/java-schema')
		assertTrue(new File(output, 'schema-changes.sql').text.contains('CUSTOMER'))
		assertTrue(new File(output, 'candidate-schema.xml').text.contains('NAME'))
		assertEquals(TaskOutcome.UP_TO_DATE, runner().build().task(':generateJavaSchema').outcome)

		source('@DbColumn(length = 20) String name, Integer age')
		assertEquals(TaskOutcome.SUCCESS, runner().build().task(':generateJavaSchema').outcome)
		assertTrue(new File(output, 'candidate-schema.xml').text.contains('AGE'))

		source('String name')
		def failed = runner().buildAndFail()
		assertTrue(failed.output.contains('needs length for type VARCHAR'), failed.output)
	}
}
