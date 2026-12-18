package com.sqlapp.gradle.plugins;

import java.io.File;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.partition.PartitionExpiry;

/**
 * Applies partition maintenance from a YAML policy file: it creates the missing
 * partitions of the current and the coming periods. Expired partitions are
 * detached only when the policy has an {@code expiry} operation and
 * {@code allowedExpiryOperations} allows it; otherwise they are reported.
 *
 * <pre>
 * applyPartitionMaintenance {
 *     dataSource { ... }
 *     policyFile = file("partition-policies.yaml")
 *     // approvedPlanFile = file("build/partition/plan.json")
 *     // allowedExpiryOperations = ["DETACH", "ARCHIVE", "DROP"]
 *     // allowDefaultRowMove = true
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
		getAllowedExpiryOperations().convention(Set.of());
		getMaxClockSkew().convention(Duration.ofMinutes(5).toString());
		getAllowDefaultRowMove().convention(false);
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

	/**
	 * Expiry operations the apply may run: DETACH, FINALIZE to finish a pending
	 * detach recorded by an earlier run, ARCHIVE and DROP for tables detached by
	 * earlier runs; none by default.
	 */
	@Input
	public abstract SetProperty<String> getAllowedExpiryOperations();

	/**
	 * Largest difference of the clocks of the database and the apply for expiry
	 * operations to run, as an ISO-8601 duration; PT5M by default.
	 */
	@Input
	public abstract Property<String> getMaxClockSkew();

	/**
	 * Allows moving the rows of a new partition out of the default partition when
	 * a policy asks for it with {@code defaultPartition.moveRows}; false by
	 * default.
	 */
	@Input
	public abstract Property<Boolean> getAllowDefaultRowMove();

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
		Set<PartitionExpiry.Action> allowed = new LinkedHashSet<>();
		for (String operation : getAllowedExpiryOperations().get()) {
			allowed.add(PartitionExpiry.Action.valueOf(operation.trim()));
		}
		command.setAllowedExpiryOperations(allowed);
		command.setMaxClockSkew(Duration.parse(getMaxClockSkew().get()));
		command.setAllowDefaultRowMove(getAllowDefaultRowMove().get());
	}
}
