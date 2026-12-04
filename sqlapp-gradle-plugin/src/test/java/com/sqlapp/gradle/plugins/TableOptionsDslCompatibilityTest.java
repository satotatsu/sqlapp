package com.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import groovy.lang.GroovyShell;

class TableOptionsDslCompatibilityTest {
	@Test
	void kotlinSupportsFixedValuesAndLambdas(@TempDir Path project) throws Exception {
		Files.writeString(project.resolve("settings.gradle.kts"), "rootProject.name = \"table-options-dsl\"");
		Files.writeString(project.resolve("build.gradle.kts"), """
				import com.sqlapp.gradle.plugins.ImportDataTask
				import com.sqlapp.data.schemas.Table
				import com.sqlapp.data.schemas.Column
				plugins { id("com.sqlapp.db") }
				val configured = tasks.register<ImportDataTask>("configuredImport") {
				    tableOptions {
				        commitPerTable(true)
				        dmlBatchSize(500)
				        optimisticLockColumn("VERSION_NO")
				        check(commitPerTable.test(Table("SMALL")))
				        check(dmlBatchSize.apply(Table("SMALL")) == 500)
				        check(optimisticLockColumn.test(Column("version_no")))
				        commitPerTable { it.name != "LARGE_TABLE" }
				        dmlBatchSize { if (it.name == "LARGE_TABLE") 100 else 500 }
				        optimisticLockColumn { it.name == "revision" }
				    }
				}
				tasks.register("verifyTableOptions") {
				    doLast {
				        val options = configured.get().tableOptions
				        check(options.commitPerTable.test(Table("SMALL")))
				        check(!options.commitPerTable.test(Table("LARGE_TABLE")))
				        check(options.dmlBatchSize.apply(Table("LARGE_TABLE")) == 100)
				        check(options.optimisticLockColumn.test(Column("revision")))
				        check(!options.optimisticLockColumn.test(Column("other")))
				        println("Kotlin TableOptions verified")
				    }
				}
				""");
		var result = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
				.withArguments("verifyTableOptions", "--offline", "--stacktrace").build();
		assertTrue(result.getOutput().contains("Kotlin TableOptions verified"));
	}

	@Test
	void groovyPropertyAssignmentsAndMethodCallsRemainCompatible() {
		new GroovyShell().evaluate("""
				import com.sqlapp.data.db.sql.TableOptions
				import com.sqlapp.data.schemas.Table
				import com.sqlapp.data.schemas.Column
				def options = new TableOptions()
				def configure = { Closure block ->
				    block = block.rehydrate(options, block.owner, block.thisObject)
				    block.resolveStrategy = Closure.DELEGATE_FIRST
				    block()
				}
				configure {
				    commitPerTable = true
				    dmlBatchSize = 500
				    optimisticLockColumn = 'version_no'
				}
				assert options.commitPerTable.test(new Table('SMALL'))
				assert options.dmlBatchSize.apply(new Table('SMALL')) == 500
				assert options.optimisticLockColumn.test(new Column('version_no'))
				configure {
				    commitPerTable = { t -> t.name != 'LARGE_TABLE' }
				    dmlBatchSize = { t -> t.name == 'LARGE_TABLE' ? 100 : 500 }
				    optimisticLockColumn = { c -> c.name == 'revision' }
				}
				assert !options.commitPerTable.test(new Table('LARGE_TABLE'))
				assert options.dmlBatchSize.apply(new Table('LARGE_TABLE')) == 100
				assert options.optimisticLockColumn.test(new Column('revision'))
				configure {
				    commitPerTable(false)
				    dmlBatchSize(250)
				    optimisticLockColumn('VERSION_NO')
				}
				assert !options.commitPerTable.test(new Table('SMALL'))
				assert options.dmlBatchSize.apply(new Table('SMALL')) == 250
				assert options.optimisticLockColumn.test(new Column('version_no'))
				configure {
				    commitPerTable { t -> t.name != 'LARGE_TABLE' }
				    dmlBatchSize { t -> t.name == 'LARGE_TABLE' ? 100 : 500 }
				    optimisticLockColumn { c -> c.name == 'revision' }
				}
				assert options.commitPerTable.test(new Table('SMALL'))
				assert !options.commitPerTable.test(new Table('LARGE_TABLE'))
				assert options.dmlBatchSize.apply(new Table('LARGE_TABLE')) == 100
				assert options.optimisticLockColumn.test(new Column('revision'))
				assert !options.optimisticLockColumn.test(new Column('other'))
				""");
	}
}
