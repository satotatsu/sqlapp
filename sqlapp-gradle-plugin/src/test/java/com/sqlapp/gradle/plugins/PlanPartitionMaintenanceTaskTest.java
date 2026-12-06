package com.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.time.Instant;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;

class PlanPartitionMaintenanceTaskTest {

	private static PlanPartitionMaintenanceTask task() {
		final Project project = ProjectBuilder.builder().build();
		project.getPluginManager().apply(DbPlugin.class);
		return (PlanPartitionMaintenanceTask) project.getTasks().getByName("planPartitionMaintenance");
	}

	@Test
	void passesThePropertiesToTheCommand() {
		final PlanPartitionMaintenanceTask task = task();
		final File policies = new File(task.getProject().getProjectDir(), "partition-policies.yaml");
		final File output = new File(task.getProject().getProjectDir(), "build/partition/plan.json");
		task.getPolicyFile().set(policies);
		task.getOutputFile().set(output);
		task.getBaseTime().set("2026-12-05T00:00:00Z");
		task.getFailOnProblems().set(false);
		final PlanPartitionMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertEquals(policies, command.getPolicyFile());
		assertEquals(output, command.getOutputFile());
		assertEquals(Instant.parse("2026-12-05T00:00:00Z"), command.getBaseTime());
		assertFalse(command.isFailOnProblems());
	}

	@Test
	void failsOnProblemsAndUsesTheCurrentTimeByDefault() {
		final PlanPartitionMaintenanceTask task = task();
		task.getPolicyFile().set(new File(task.getProject().getProjectDir(), "partition-policies.yaml"));
		final PlanPartitionMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertTrue(command.isFailOnProblems());
		assertNull(command.getBaseTime());
		assertNull(command.getOutputFile());
	}
}
