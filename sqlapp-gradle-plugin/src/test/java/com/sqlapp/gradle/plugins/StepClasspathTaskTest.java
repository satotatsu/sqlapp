/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand;
import com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand;
import com.sqlapp.gradle.plugins.util.StepClasspathFiles;

/**
 * Step classes compiled from a project source set reach the commands through
 * {@code stepClasspath.from(sourceSet.output)}, also when the build has created
 * only some of the output directories.
 */
class StepClasspathTaskTest {

	private static SourceSet transformSourceSet(final Project project) {
		project.getPluginManager().apply("java");
		return project.getExtensions().getByType(JavaPluginExtension.class).getSourceSets().create("transform");
	}

	@Test
	void sourceSetOutputPassesOnlyTheDirectoriesTheBuildCreated() throws Exception {
		var project = ProjectBuilder.builder().build();
		var transform = transformSourceSet(project);
		var models = project.getTasks().register("models", ExecuteMigrationModelsTask.class).get();
		var pipeline = project.getTasks().register("pipeline", RunMigrationPipelineTask.class).get();
		models.getConfigurationFile().set(project.file("models.yaml"));
		models.getStepClasspath().from(transform.getOutput());
		pipeline.getStepClasspath().from(transform.getOutput());

		// Compiled Java classes, but no resources directory.
		File classes = transform.getOutput().getClassesDirs().getFiles().stream()
				.filter(f -> f.getPath().replace('\\', '/').endsWith("classes/java/transform")).findFirst()
				.orElseThrow();
		Files.createDirectories(classes.toPath());
		File resources = transform.getOutput().getResourcesDir();
		assertFalse(resources.exists());
		assertTrue(models.getStepClasspath().getFiles().contains(resources));

		var modelCommand = new ExecuteMigrationModelsCommand();
		models.beforeRun(modelCommand);
		assertEquals(List.of(classes), modelCommand.getStepClasspath());
		assertEquals(List.of(classes), StepClasspathFiles.existing(pipeline.getStepClasspath()));

		// Once resources exist they are passed too, after the classes, in order.
		Files.createDirectories(resources.toPath());
		var withResources = new ExecuteMigrationModelsCommand();
		models.beforeRun(withResources);
		assertEquals(List.of(classes, resources), withResources.getStepClasspath());
	}

	@Test
	void anEmptyStepClasspathStaysEmpty() {
		var project = ProjectBuilder.builder().build();
		var models = project.getTasks().register("models", ExecuteMigrationModelsTask.class).get();
		models.getConfigurationFile().set(project.file("models.yaml"));
		var command = new ExecuteMigrationModelsCommand();
		models.beforeRun(command);
		assertEquals(List.of(), command.getStepClasspath());
		assertNotNull(new RunMigrationPipelineCommand().getStepClasspath());
	}
}
