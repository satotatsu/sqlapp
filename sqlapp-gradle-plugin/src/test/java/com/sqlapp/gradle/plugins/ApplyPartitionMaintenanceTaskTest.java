package com.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.time.Duration;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;

class ApplyPartitionMaintenanceTaskTest {

	private static ApplyPartitionMaintenanceTask task() {
		final Project project = ProjectBuilder.builder().build();
		project.getPluginManager().apply(DbPlugin.class);
		return (ApplyPartitionMaintenanceTask) project.getTasks().getByName("applyPartitionMaintenance");
	}

	@Test
	void recordsUnderTheProjectDirectoryByDefault() {
		final ApplyPartitionMaintenanceTask task = task();
		final File projectDir = task.getProject().getProjectDir();
		task.getPolicyFile().set(new File(projectDir, "config/partition-policies.yaml"));
		final ApplyPartitionMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertEquals(new File(projectDir, "partition-maintenance/runs"), command.getRunDirectory());
		assertEquals(Duration.ofSeconds(3), command.getLockTimeout());
		assertEquals(Duration.ofSeconds(30), command.getStatementTimeout());
		assertNull(command.getApprovedPlanFile());
	}

	@Test
	void passesThePropertiesToTheCommand() {
		final ApplyPartitionMaintenanceTask task = task();
		final File projectDir = task.getProject().getProjectDir();
		task.getPolicyFile().set(new File(projectDir, "policies.yaml"));
		task.getApprovedPlanFile().set(new File(projectDir, "build/plan.json"));
		task.getRunDirectory().set(new File(projectDir, "records"));
		task.getLockTimeout().set("PT1S");
		task.getStatementTimeout().set("PT2M");
		final ApplyPartitionMaintenanceCommand command = task.internalCommand();
		task.beforeRun(command);
		assertEquals(new File(projectDir, "build/plan.json"), command.getApprovedPlanFile());
		assertEquals(new File(projectDir, "records"), command.getRunDirectory());
		assertEquals(Duration.ofSeconds(1), command.getLockTimeout());
		assertEquals(Duration.ofMinutes(2), command.getStatementTimeout());
	}

	@Test
	void rejectsADurationThatIsNotIso8601() {
		final ApplyPartitionMaintenanceTask task = task();
		task.getPolicyFile().set(new File(task.getProject().getProjectDir(), "policies.yaml"));
		task.getLockTimeout().set("3s");
		assertThrows(RuntimeException.class, () -> task.beforeRun(task.internalCommand()));
	}
}
