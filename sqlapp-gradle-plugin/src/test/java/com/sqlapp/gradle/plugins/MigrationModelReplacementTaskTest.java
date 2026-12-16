/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.*;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand;
import com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement;

class MigrationModelReplacementTaskTest {
	@Test
	void modelAndPipelineDefaultsAndOverridesReachCommands() {
		var project = ProjectBuilder.builder().build();
		var models = project.getTasks().create("models", ExecuteMigrationModelsTask.class);
		var pipeline = project.getTasks().create("pipeline", RunMigrationPipelineTask.class);
		models.getConfigurationFile().set(project.file("models.yaml"));
		pipeline.getConfigurationFile().set(project.file("pipeline.yaml"));
		assertEquals(Replacement.AUTO, new ExecuteMigrationModelsCommand().getReplacement());
		assertEquals(Replacement.AUTO, new RunMigrationPipelineCommand().getReplacement());
		assertEquals("AUTO", models.getReplacement().get());
		assertEquals("AUTO", pipeline.getReplacement().get());
		for (var replacement : Replacement.values()) {
			models.getReplacement().set(" " + replacement.name().toLowerCase(java.util.Locale.ROOT) + " ");
			pipeline.getReplacement().set(replacement.name());
			var modelCommand = new ExecuteMigrationModelsCommand();
			var pipelineCommand = new RunMigrationPipelineCommand();
			models.beforeRun(modelCommand);
			pipeline.beforeRun(pipelineCommand);
			assertEquals(replacement, modelCommand.getReplacement());
			assertEquals(replacement, pipelineCommand.getReplacement());
			assertFalse(modelCommand.isRebuildStructure());
			assertFalse(pipelineCommand.isRebuildStructure());
		}
		models.getRebuildStructure().set(true);
		pipeline.getRebuildStructure().set(true);
		var modelCommand = new ExecuteMigrationModelsCommand();
		var pipelineCommand = new RunMigrationPipelineCommand();
		models.beforeRun(modelCommand);
		pipeline.beforeRun(pipelineCommand);
		assertTrue(modelCommand.isRebuildStructure());
		assertTrue(pipelineCommand.isRebuildStructure());
	}
}
