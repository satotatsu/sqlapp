package com.sqlapp.gradle.plugins;

import java.io.File;
import java.time.Duration;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;

/**
 * Applies partition maintenance from a YAML policy file: it creates the missing
 * partitions of the current and the coming periods. Expired partitions are only
 * reported.
 *
 * <pre>
 * applyPartitionMaintenance {
 *     dataSource { ... }
 *     policyFile = file("partition-policies.yaml")
 *     // approvedPlanFile = file("build/partition/plan.json")
 * }
 * </pre>
 *
 * The run is recorded under {@code runDirectory}, by default
 * {@code <project directory>/partition-maintenance/runs}.
 */
@DisableCachingByDefault(because = "Changes live database state")
public abstract class ApplyPartitionMaintenanceTask extends AbstractDbTask<ApplyPartitionMaintenanceCommand> {

	public ApplyPartitionMaintenanceTask() {
		getRunDirectory().convention(getProject().getLayout().getProjectDirectory()
				.dir(ApplyPartitionMaintenanceCommand.DEFAULT_RUN_DIRECTORY));
		getLockTimeout().convention(Duration.ofSeconds(3).toString());
		getStatementTimeout().convention(Duration.ofSeconds(30).toString());
	}

	public void call(Action<ApplyPartitionMaintenanceTask> action) {
		action.execute(this);
	}

	/** YAML policy file. */
	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getPolicyFile();

	/** Plan written by planPartitionMaintenance to check the apply against. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getApprovedPlanFile();

	/** Directory of the run records. */
	@Internal
	public abstract DirectoryProperty getRunDirectory();

	/** Longest wait for one lock, as an ISO-8601 duration such as PT3S. */
	@Input
	public abstract Property<String> getLockTimeout();

	/** Longest time of one statement, as an ISO-8601 duration such as PT30S. */
	@Input
	public abstract Property<String> getStatementTimeout();

	@Override
	protected ApplyPartitionMaintenanceCommand createCommand() {
		return new ApplyPartitionMaintenanceCommand();
	}

	@Override
	protected void beforeRun(ApplyPartitionMaintenanceCommand command) {
		command.setPolicyFile(getPolicyFile().get().getAsFile());
		if (getApprovedPlanFile().isPresent()) {
			command.setApprovedPlanFile(getApprovedPlanFile().get().getAsFile());
		}
		File runDirectory = getRunDirectory().get().getAsFile();
		command.setRunDirectory(runDirectory);
		command.setLockTimeout(Duration.parse(getLockTimeout().get()));
		command.setStatementTimeout(Duration.parse(getStatementTimeout().get()));
	}
}
