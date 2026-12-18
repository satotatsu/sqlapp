package com.sqlapp.gradle.plugins;

import java.time.Instant;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;

/**
 * Plans partition maintenance from a YAML policy file. The database is read and
 * not changed.
 *
 * <pre>
 * planPartitionMaintenance {
 *     dataSource { ... }
 *     policyFile = file("partition-policies.yaml")
 *     outputFile = layout.buildDirectory.file("partition/plan.json")
 * }
 * </pre>
 */
@DisableCachingByDefault(because = "Reads live database state")
public abstract class PlanPartitionMaintenanceTask extends AbstractDbTask<PlanPartitionMaintenanceCommand> {

	public PlanPartitionMaintenanceTask() {
		getFailOnProblems().convention(true);
		getRunDirectory().convention(getProject().getLayout().getProjectDirectory()
				.dir(ApplyPartitionMaintenanceCommand.DEFAULT_RUN_DIRECTORY));
	}

	public void call(Action<PlanPartitionMaintenanceTask> action) {
		action.execute(this);
	}

	/** YAML policy file. */
	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getPolicyFile();

	/** JSON plan to write. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getOutputFile();

	/**
	 * Time to plan for, as an ISO-8601 instant such as 2026-12-05T00:00:00Z; the
	 * current time when not set.
	 */
	@Input
	@Optional
	public abstract Property<String> getBaseTime();

	/**
	 * Directory of the apply records, read to plan the archive and drop of tables
	 * detached by earlier runs; the default of applyPartitionMaintenance.
	 */
	@Internal
	public abstract DirectoryProperty getRunDirectory();

	/**
	 * Fails when a policy is UNSUPPORTED or VALIDATION_FAILED, or the archive or
	 * drop of detached tables has an error; {@code true} by default.
	 */
	@Input
	public abstract Property<Boolean> getFailOnProblems();

	@Override
	protected PlanPartitionMaintenanceCommand createCommand() {
		return new PlanPartitionMaintenanceCommand();
	}

	@Override
	protected void beforeRun(PlanPartitionMaintenanceCommand command) {
		command.setPolicyFile(getPolicyFile().get().getAsFile());
		if (getOutputFile().isPresent()) {
			command.setOutputFile(getOutputFile().get().getAsFile());
		}
		if (getBaseTime().isPresent()) {
			command.setBaseTime(Instant.parse(getBaseTime().get()));
		}
		command.setFailOnProblems(getFailOnProblems().get());
		command.setRunDirectory(getRunDirectory().get().getAsFile());
	}
}
