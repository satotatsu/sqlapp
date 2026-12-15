/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.schemas.migration.MigrationModelPlan;
import com.sqlapp.data.schemas.migration.MigrationNodeManifest;
import com.sqlapp.data.schemas.migration.MigrationTransformPlan;
import com.sqlapp.data.schemas.migration.MigrationTreeStep;
import com.sqlapp.exceptions.CommandException;

/**
 * YAML steps without a database: resolution, class loading and fingerprints.
 */
class MigrationStepYamlTest {
	@TempDir
	Path directory;

	static final String STEP = """
			sources:
			  - name: lines
			    table: mart.order_lines
			steps:
			  - name: explode
			    class: %s
			    version: "1"
			    reads: [input]
			    writes: [mart.orders, mart.order_lines]
			    replacement: replace
			    parameters: {factor: 2}
			    dataTests:
			      - table: mart.order_lines
			        notNull: [order_id]
			      - table: mart.orders
			        notNull: [id]
			      - table: mart.order_lines
			        relationships: {column: order_id, to: mart.orders, field: id}
			models:
			  - name: input
			    query: SELECT 1 AS id, 10 AS value
			  - name: summary
			    materialized: table
			    query: SELECT sum(amount) AS amount FROM /*$source('lines')*/x
			""";

	Path compiled(String name, String property) throws Exception {
		return StepClassCompiler.compile(directory.resolve(name), "example", name,
				StepClassCompiler.explode("example", name, property));
	}

	MigrationModelConfigurationResolver.Resolution resolve(String yaml, MigrationStepClasses classes) throws Exception {
		Files.writeString(directory.resolve("models.yaml"), yaml);
		return new MigrationModelConfigurationResolver(classes).resolve(directory.resolve("models.yaml").toFile());
	}

	@Test
	void stepsResolveWithoutInitializingTheirClass() throws Exception {
		String property = "sqlapp.test.yaml." + System.nanoTime();
		Path classes = compiled("ExplodeA", property);
		try (var stepClasses = new MigrationStepClasses(StepClassCompiler.classpath(classes))) {
			var resolved = resolve(STEP.formatted("example.ExplodeA"), stepClasses);
			assertNull(System.getProperty(property), "review must not run static initializers");
			MigrationTransformPlan transform = resolved.transform();
			assertEquals(List.of("input", "explode", "summary"),
					transform.nodes().stream().map(MigrationTransformPlan.Node::name).toList());
			MigrationTreeStep step = transform.steps().getFirst();
			assertEquals(MigrationTreeStep.Replacement.REPLACE, step.replacement());
			assertEquals(Map.of("factor", 2), step.parameters());
			assertTrue(step.tables().isEmpty());
			assertTrue(step.logic().contains("class=example.ExplodeA"));
			assertTrue(step.logic().contains("classpath=" + stepClasses.digest()));
			var tests = resolved.dataTests().stream().filter(MigrationModelDataTest::isStepTest).toList();
			assertEquals(3, tests.size());
			assertEquals(List.of("explode.mart.order_lines.not_null(order_id)", "explode.mart.orders.not_null(id)"),
					tests.subList(0, 2).stream().map(MigrationModelDataTest::id).toList());
			assertEquals("mart.orders", tests.get(2).to());
			// The manifest carries the step and its dependencies.
			MigrationNodeManifest manifest = transform.nodeManifest();
			assertEquals(List.of("input"), manifest.nodes().get("explode").dependencies());
			assertEquals(List.of("explode"), manifest.nodes().get("summary").dependencies());
			assertEquals(java.util.Set.of(), transform.modifiedAndDownstream(manifest));
		}
	}

	@Test
	void classPathChangesAndVersionsChangeTheFingerprint() throws Exception {
		Path classes = compiled("ExplodeB", "sqlapp.test.unused.b");
		String yaml = STEP.formatted("example.ExplodeB");
		MigrationTransformPlan first;
		try (var stepClasses = new MigrationStepClasses(StepClassCompiler.classpath(classes))) {
			first = resolve(yaml, stepClasses).transform();
		}
		Files.writeString(classes.resolve("note.txt"), "changed");
		try (var stepClasses = new MigrationStepClasses(StepClassCompiler.classpath(classes))) {
			var changed = resolve(yaml, stepClasses).transform();
			assertNotEquals(first.fingerprint(), changed.fingerprint());
			// Every step and its downstream nodes are selected again.
			assertEquals(java.util.Set.of("explode", "summary"), changed.modifiedAndDownstream(first.nodeManifest()));
		}
		try (var stepClasses = new MigrationStepClasses(StepClassCompiler.classpath(classes))) {
			var stable = resolve(yaml, stepClasses).transform();
			var bumped = resolve(yaml.replace("version: \"1\"", "version: \"2\""), stepClasses).transform();
			assertNotEquals(stable.fingerprint(), bumped.fingerprint());
			assertEquals(java.util.Set.of("explode", "summary"), bumped.modifiedAndDownstream(stable.nodeManifest()));
		}
	}

	@Test
	void yamlParameterTypeChangesSelectTheStepAndDownstream() throws Exception {
		Path classes = compiled("ExplodeTyped", "sqlapp.test.unused.typed");
		try (var stepClasses = new MigrationStepClasses(StepClassCompiler.classpath(classes))) {
			String yaml = STEP.formatted("example.ExplodeTyped");
			var first = resolve(yaml, stepClasses).transform();
			var changed = resolve(yaml.replace("factor: 2", "factor: \"2\""), stepClasses).transform();
			assertNotEquals(first.fingerprint(), changed.fingerprint());
			assertEquals(java.util.Set.of("explode", "summary"), changed.modifiedAndDownstream(first.nodeManifest()));
		}
	}

	@Test
	void plansWithoutStepsKeepTheModelFingerprint() throws Exception {
		var resolved = resolve("""
				models:
				  - name: only
				    query: SELECT 1 AS id
				""", new MigrationStepClasses(List.of()));
		MigrationModelPlan plan = resolved.plan();
		assertEquals(plan.fingerprint(), resolved.transform().fingerprint());
		assertEquals(plan.nodeManifest(), resolved.transform().nodeManifest());
	}

	@Test
	void invalidStepsAreRejectedWithTheStepName() throws Exception {
		Path classes = compiled("ExplodeC", "sqlapp.test.unused.c");
		try (var stepClasses = new MigrationStepClasses(StepClassCompiler.classpath(classes))) {
			String yaml = STEP.formatted("example.ExplodeC");
			assertRejected(
					yaml.replace("writes: [mart.orders, mart.order_lines]", "writes: [orders, mart.order_lines]"),
					stepClasses, "schema.table");
			assertRejected(yaml.replace("    replacement: replace\n", ""), stepClasses, "explicit replacement");
			assertRejected(yaml.replace("replacement: replace", "replacement: merge"), stepClasses,
					"replace or append");
			assertRejected(yaml.replace("    version: \"1\"\n", ""), stepClasses, "needs a version");
			assertRejected(yaml.replace("example.ExplodeC", "example.Missing"), stepClasses,
					"class example.Missing is not found on stepClasspath");
			assertRejected(yaml.replace("example.ExplodeC", "java.lang.String"), stepClasses,
					"does not implement MigrationTreeStep.Work");
			assertRejected(yaml.replace("      - table: mart.order_lines\n        notNull: [order_id]\n",
					"      - notNull: [order_id]\n"), stepClasses, "needs table");
			assertRejected(yaml.replace("table: mart.orders\n", "table: mart.other\n"), stepClasses,
					"not one of its writes");
			assertRejected(yaml.replace("to: mart.orders", "to: mart.other"), stepClasses, "not one of its writes");
			assertRejected(yaml.replace("    query: SELECT 1 AS id, 10 AS value\n",
					"    query: SELECT 1 AS id, 10 AS value\n    dataTests:\n      - table: mart.orders\n        notNull: [id]\n"),
					stepClasses, "only a step's test uses");
		}
		try (var none = new MigrationStepClasses(List.of())) {
			assertRejected(STEP.formatted("example.ExplodeC"), none, "set stepClasspath");
		}
	}

	@Test
	void stepClasspathRejectsSqlappClassesAndMissingEntries() throws Exception {
		Path withSqlapp = Files.createDirectories(directory.resolve("bad/com/sqlapp"));
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> new MigrationStepClasses(List.of(withSqlapp.getParent().getParent().toFile()))).getMessage()
				.contains("sqlapp classes"));
		Path jar = directory.resolve("bad.jar");
		try (var out = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
			out.putNextEntry(new java.util.zip.ZipEntry("com/sqlapp/X.class"));
			out.closeEntry();
		}
		assertThrows(IllegalArgumentException.class, () -> new MigrationStepClasses(List.of(jar.toFile())));
		assertThrows(IllegalArgumentException.class,
				() -> new MigrationStepClasses(List.of(directory.resolve("missing").toFile())));
	}

	@Test
	void theInstanceIsCreatedOnlyWhenTheWorkRuns() throws Exception {
		String property = "sqlapp.test.work." + System.nanoTime();
		Path classes = compiled("ExplodeD", property);
		try (var stepClasses = new MigrationStepClasses(StepClassCompiler.classpath(classes))) {
			var type = stepClasses.load("explode", "example.ExplodeD");
			var work = stepClasses.work("explode", type);
			assertNull(System.getProperty(property));
			// Running creates the instance, which initializes the class; the work then
			// fails on the missing context, after initialization.
			assertThrows(RuntimeException.class, () -> work.run(null, null));
			assertEquals("true", System.getProperty(property));
		}
	}

	@Test
	void pipelineRejectsStepsOnAnotherEngineBeforeLoading() throws Exception {
		Path classes = compiled("ExplodeE", "sqlapp.test.unused.e");
		Files.writeString(directory.resolve("models.yaml"), STEP.formatted("example.ExplodeE"));
		Files.writeString(directory.resolve("load.yaml"), """
				formatVersion: 1
				source: src
				target: work
				tables: [RAW]
				schemaMode: CREATE_MISSING
				""");
		Files.writeString(directory.resolve("publish.yaml"), """
				formatVersion: 1
				source: work
				target: dst
				tables: [summary]
				schemaMode: CREATE_MISSING
				""");
		Files.writeString(directory.resolve("pipeline.yaml"), """
				formatVersion: 1
				load: load.yaml
				models: models.yaml
				publish: publish.yaml
				""");
		var engine = new com.zaxxer.hikari.HikariDataSource();
		engine.setJdbcUrl("jdbc:duckdb:" + directory.resolve("work.duckdb").toString().replace('\\', '/'));
		var other = new org.hsqldb.jdbc.JDBCDataSource();
		other.setUrl("jdbc:hsqldb:mem:steps_" + java.util.UUID.randomUUID());
		other.setUser("SA");
		try (engine) {
			var pipeline = new com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand();
			pipeline.setConfigurationFile(directory.resolve("pipeline.yaml").toFile());
			pipeline.setWorkspaceDirectory(directory.resolve("runs").toFile());
			pipeline.setDataSource(engine);
			pipeline.setSourceDataSource(other);
			pipeline.setTargetDataSource(other);
			pipeline.setCloseDataSource(false);
			pipeline.setStepClasspath(StepClassCompiler.classpath(classes));
			String fingerprint = pipeline.validateInputs().fingerprint();
			pipeline.setAllowExecution(true);
			pipeline.setExpectedConfigurationFingerprint(fingerprint);
			var failure = assertThrows(IllegalArgumentException.class, pipeline::run);
			assertTrue(failure.getMessage().contains("tree steps"), failure.getMessage());
			assertFalse(Files.exists(directory.resolve("runs")), "no run may start");
		}
	}

	void assertRejected(String yaml, MigrationStepClasses classes, String message) throws Exception {
		var failure = assertThrows(CommandException.class, () -> resolve(yaml, classes));
		assertTrue(failure.getMessage().contains(message), failure.getMessage());
	}
}
