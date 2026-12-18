/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import org.gradle.api.Action;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand;

/** Tests and builds YAML-defined SELECT models inside the connected engine. */
@DisableCachingByDefault(because = "Executes mutations against a database")
public abstract class ExecuteMigrationModelsTask extends AbstractDbTask<ExecuteMigrationModelsCommand> {
	public ExecuteMigrationModelsTask() {
		getModifiedOnly().convention(false);
		getUnitTestsEnabled().convention(true);
		getTestOnly().convention(false);
		getDataTestsEnabled().convention(true);
		getFullRefresh().convention(false);
		getReplacement().convention("AUTO");
		getRebuildStructure().convention(false);
		getStrictReferences().convention(false);
	}

	public void call(final Action<ExecuteMigrationModelsTask> action) {
		action.execute(this);
	}

	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getConfigurationFile();

	/**
	 * Read as the baseline of modifiedOnly and rewritten after a complete build.
	 */
	@Internal
	public abstract RegularFileProperty getStateFile();

	/**
	 * Transfer name mapping with the declared column types of table models, written
	 * after a complete build. Use it as {@code mappingFile} of the transfer from
	 * the engine to the target.
	 */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getTargetMappingFile();

	@Input
	public abstract Property<Boolean> getModifiedOnly();

	@Input
	public abstract Property<Boolean> getUnitTestsEnabled();

	@Input
	public abstract Property<Boolean> getTestOnly();

	/** Run the data tests of the built models after a complete build. */
	@Input
	public abstract Property<Boolean> getDataTestsEnabled();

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
	 * Drop and recreate a model output whose kind or structure changed, together
	 * with the selected sqlapp-managed views that depend on it, inside the run
	 * transaction (PostgreSQL only). Indexes, grants, comments and other objects
	 * that sqlapp does not recreate are lost; they are logged before the run.
	 * Default false: such a change fails before any output changes.
	 */
	@Input
	public abstract Property<Boolean> getRebuildStructure();

	/**
	 * Fail before building when model SQL reads a model or source table by name
	 * without a reference. The YAML key {@code strictReferences} also enables it.
	 */
	@Input
	public abstract Property<Boolean> getStrictReferences();

	@Override
	protected void beforeRun(final ExecuteMigrationModelsCommand command) {
		command.setConfigurationFile(getConfigurationFile().get().getAsFile());
		command.setStateFile(getStateFile().isPresent() ? getStateFile().get().getAsFile() : null);
		command.setTargetMappingFile(
				getTargetMappingFile().isPresent() ? getTargetMappingFile().get().getAsFile() : null);
		command.setModifiedOnly(getModifiedOnly().get());
		command.setUnitTestsEnabled(getUnitTestsEnabled().get());
		command.setTestOnly(getTestOnly().get());
		command.setDataTestsEnabled(getDataTestsEnabled().get());
		command.setFullRefresh(getFullRefresh().get());
		command.setReplacement(com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement
				.valueOf(getReplacement().get().trim().toUpperCase(java.util.Locale.ROOT)));
		command.setLockTimeout(getLockTimeout().isPresent() ? java.time.Duration.parse(getLockTimeout().get()) : null);
		command.setStrictReferences(getStrictReferences().get());
		command.setRebuildStructure(getRebuildStructure().get());
		command.setStepClasspath(com.sqlapp.gradle.plugins.util.StepClasspathFiles.existing(getStepClasspath()));
	}

	@Override
	protected ExecuteMigrationModelsCommand createCommand() {
		return new ExecuteMigrationModelsCommand();
	}
}
