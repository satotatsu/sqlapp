/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import org.gradle.api.Action;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.diagnostics.RehearseDdlCommand;
import com.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;

/**
 * Rehearses a migration on an empty, disposable database: creates the schema
 * before the change, runs the generated diff SQL (or {@code sqlFiles}),
 * compares the result with the schema after the change and drops what it
 * created. A failed rehearsal fails the build after the reports are written.
 *
 * <pre>
 * rehearseDdl {
 *     beforeSchemaFile = file("schema/before.xml")
 *     afterSchemaFile = file("schema/after.xml")
 *     rehearsalEnabled = true
 *     dataSource {
 *         jdbcUrl = providers.environmentVariable('SQLAPP_REHEARSAL_JDBC_URL')
 *         username = providers.environmentVariable('SQLAPP_REHEARSAL_USER')
 *         password = providers.environmentVariable('SQLAPP_REHEARSAL_PASSWORD')
 *     }
 *     reportFile = layout.buildDirectory.file("reports/ddl-rehearsal.json")
 *     markdownReportFile = layout.buildDirectory.file("reports/ddl-rehearsal.md")
 * }
 * </pre>
 */
@DisableCachingByDefault(because = "The task runs DDL on a database")
public abstract class RehearseDdlTask extends AbstractDbTask<RehearseDdlCommand>
		implements OptionalDataSourceTaskProperty {

	public RehearseDdlTask() {
		getOutputs().upToDateWhen(task -> false);
	}

	public void call(final Action<RehearseDdlTask> action) {
		action.execute(this);
	}

	/** Schema XML before the change. */
	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getBeforeSchemaFile();

	/** Schema XML after the change. */
	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getAfterSchemaFile();

	/**
	 * Hand-written migration files rehearsed instead of the generated diff, in
	 * order.
	 */
	@InputFiles
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract ConfigurableFileCollection getSqlFiles();

	/** Confirms that the data source is an empty, disposable rehearsal database. */
	@Input
	@Optional
	public abstract Property<Boolean> getRehearsalEnabled();

	/** Keeps the created objects for inspection; false by default. */
	@Input
	@Optional
	public abstract Property<Boolean> getKeepObjects();

	/**
	 * Fails when the schema before the change cannot be created; false by default.
	 */
	@Input
	@Optional
	public abstract Property<Boolean> getFailOnIndeterminate();

	/** Timeout of each statement in seconds. */
	@Input
	@Optional
	public abstract Property<Integer> getStatementTimeoutSeconds();

	/** YAML policy of the comparison after the migration. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getPolicyFile();

	/** JSON report. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getReportFile();

	/** Markdown report. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getMarkdownReportFile();

	/** Schema XML of the database after the migration. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getNormalizedSchemaFile();

	@Override
	protected RehearseDdlCommand createCommand() {
		return new RehearseDdlCommand();
	}

	@Override
	protected void beforeRun(final RehearseDdlCommand command) {
		command.setBeforeSchemaFile(getBeforeSchemaFile().get().getAsFile());
		command.setAfterSchemaFile(getAfterSchemaFile().get().getAsFile());
		command.setSqlFiles(new java.util.ArrayList<>(getSqlFiles().getFiles()));
		command.setRehearsalEnabled(getRehearsalEnabled().getOrElse(false));
		command.setKeepObjects(getKeepObjects().getOrElse(false));
		command.setFailOnIndeterminate(getFailOnIndeterminate().getOrElse(false));
		if (getStatementTimeoutSeconds().isPresent()) {
			command.setStatementTimeoutSeconds(getStatementTimeoutSeconds().get());
		}
		if (getPolicyFile().isPresent()) {
			command.setPolicyFile(getPolicyFile().get().getAsFile());
		}
		if (getReportFile().isPresent()) {
			command.setReportFile(getReportFile().get().getAsFile());
		}
		if (getMarkdownReportFile().isPresent()) {
			command.setMarkdownReportFile(getMarkdownReportFile().get().getAsFile());
		}
		if (getNormalizedSchemaFile().isPresent()) {
			command.setNormalizedSchemaFile(getNormalizedSchemaFile().get().getAsFile());
		}
	}
}
