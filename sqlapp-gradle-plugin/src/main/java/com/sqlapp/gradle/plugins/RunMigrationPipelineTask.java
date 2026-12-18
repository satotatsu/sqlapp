/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.migration.pipeline.RunMigrationPipelineCommand;
import com.sqlapp.gradle.plugins.extension.DataSourceExtension;

/**
 * Loads the engine, builds the models and publishes them to the target as one
 * job. {@code dataSource} is the engine. Without {@code allowExecution} the
 * task only reports the fingerprint to approve.
 */
@DisableCachingByDefault(because = "Inspects live databases and may execute transfers and model builds")
public abstract class RunMigrationPipelineTask extends AbstractDbTask<RunMigrationPipelineCommand> {
	public RunMigrationPipelineTask() {
		setSourceDataSource(getProject().getObjects().newInstance(DataSourceExtension.class));
		setTargetDataSource(getProject().getObjects().newInstance(DataSourceExtension.class));
		getAllowExecution().convention(false);
		getFullRefresh().convention(false);
		getReplacement().convention("AUTO");
		getRebuildStructure().convention(false);
		getPreviewLoad().convention(false);
		getStrictReferences().convention(false);
		getWorkspaceDirectory()
				.convention(getProject().getLayout().getBuildDirectory().dir("sqlapp-migration/pipeline"));
		getOutputs().upToDateWhen(task -> false);
	}

	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getConfigurationFile();

	@Input
	@Optional
	public abstract Property<String> getExpectedConfigurationFingerprint();

	@Input
	public abstract Property<Boolean> getAllowExecution();

	/** Rebuild incremental models from all rows. */
	@Input
	public abstract Property<Boolean> getFullRefresh();

	/**
	 * How a compatible existing model table is refilled when it is rebuilt from all
	 * rows: {@code AUTO} (default; the engine chooses its safe operation),
	 * {@code TRUNCATE} or {@code DELETE}. PostgreSQL resolves AUTO to TRUNCATE;
	 * YugabyteDB and CockroachDB resolve it to DELETE. Unsupported explicit
	 * operations fail before output changes.
	 */
	@Input
	public abstract Property<String> getReplacement();

	/**
	 * Longest wait for one lock in the run transaction as an ISO-8601 duration,
	 * such as {@code PT10S}; unset uses the engine default (3 seconds on
	 * PostgreSQL).
	 */
	@Input
	@Optional
	public abstract Property<String> getLockTimeout();

	/**
	 * Directories and jar files with the Java work classes of the model YAML
	 * {@code steps}, for example {@code sourceSets.transform.output}: the classes
	 * compiled from the project's own Java sources. Directories that the build has
	 * not created, such as a resources directory without resources, are left out.
	 * Their content is part of the step fingerprints; logic elsewhere on the class
	 * path needs a new step version when it changes. Must not contain sqlapp
	 * classes.
	 */
	@org.gradle.api.tasks.Classpath
	public abstract org.gradle.api.file.ConfigurableFileCollection getStepClasspath();

	/**
	 * Let the MODELS step drop and recreate outputs whose kind or structure
	 * changed, with the selected sqlapp-managed views that depend on them
	 * (PostgreSQL only). It is part of the configuration fingerprint; in review
	 * only, with the engine dataSource, the known rebuilds and what they lose are
	 * listed. Default false.
	 */
	@Input
	public abstract Property<Boolean> getRebuildStructure();

	/**
	 * ID of the latest, failed run to resume: its leading steps that succeeded with
	 * unchanged definitions are carried over, the others run again.
	 */
	@Input
	@Optional
	public abstract Property<String> getResumeRun();

	/**
	 * In review only, also review the load jobs against the source and the engine
	 * (no rows copied) and log the incremental windows and warnings.
	 */
	@Input
	public abstract Property<Boolean> getPreviewLoad();

	/** Fail the MODELS step when model SQL reads a relation without a reference. */
	@Input
	public abstract Property<Boolean> getStrictReferences();

	/** One directory per run, holding the run report and the transfer reports. */
	@OutputDirectory
	public abstract DirectoryProperty getWorkspaceDirectory();

	/** Database read by the load job; required when the pipeline has one. */
	@Nested
	public abstract DataSourceExtension getSourceDataSource();

	public abstract void setSourceDataSource(DataSourceExtension value);

	public void sourceDataSource(final Action<DataSourceExtension> action) {
		action.execute(getSourceDataSource());
	}

	/** Database written by the publish job. */
	@Nested
	public abstract DataSourceExtension getTargetDataSource();

	public abstract void setTargetDataSource(DataSourceExtension value);

	public void targetDataSource(final Action<DataSourceExtension> action) {
		action.execute(getTargetDataSource());
	}

	private void inputs(final RunMigrationPipelineCommand command) {
		command.setConfigurationFile(getConfigurationFile().get().getAsFile());
		command.setWorkspaceDirectory(getWorkspaceDirectory().get().getAsFile());
		command.setAllowExecution(getAllowExecution().get());
		command.setFullRefresh(getFullRefresh().get());
		command.setReplacement(com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement
				.valueOf(getReplacement().get().trim().toUpperCase(java.util.Locale.ROOT)));
		command.setLockTimeout(getLockTimeout().isPresent() ? java.time.Duration.parse(getLockTimeout().get()) : null);
		command.setRebuildStructure(getRebuildStructure().get());
		command.setStepClasspath(com.sqlapp.gradle.plugins.util.StepClasspathFiles.existing(getStepClasspath()));
		command.setResumeRun(getResumeRun().getOrNull());
		command.setPreviewLoad(getPreviewLoad().getOrElse(false));
		command.setStrictReferences(getStrictReferences().getOrElse(false));
		command.setExpectedConfigurationFingerprint(getExpectedConfigurationFingerprint().getOrNull());
	}

	@Override
	protected void initializeCommand(final RunMigrationPipelineCommand command) {
		inputs(command);
		try {
			command.validateInputs();
		} catch (final java.io.IOException failure) {
			throw new GradleException("Invalid migration pipeline definition.", failure);
		}
		super.initializeCommand(command);
	}

	@Override
	protected void beforeRun(final RunMigrationPipelineCommand command) {
		inputs(command);
		final boolean preview = !getAllowExecution().get() && getPreviewLoad().getOrElse(false);
		if (!getAllowExecution().get() && !preview) {
			return;
		}
		try {
			if (getSourceDataSource().isConfigured()) {
				command.setSourceDataSource(getSourceDataSource().createDataSource());
			}
			// A preview reads the source and the engine only.
			if (!preview) {
				command.setTargetDataSource(getTargetDataSource().createDataSource());
			}
		} catch (final RuntimeException failure) {
			// Only the failure type: the message may contain connection details.
			throw new IllegalArgumentException(
					"Unable to configure the source or target connection (" + failure.getClass().getName() + ").");
		}
	}

	@Override
	protected RunMigrationPipelineCommand createCommand() {
		return new RunMigrationPipelineCommand();
	}
}
