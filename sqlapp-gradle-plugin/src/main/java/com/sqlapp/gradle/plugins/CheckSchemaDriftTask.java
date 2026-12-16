/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.diagnostics.CheckSchemaDriftCommand;
import com.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;

/**
 * Checks whether a database still matches its expected Schema XML. The actual
 * side is an {@code actualSchemaFile}, or the database of the configured data
 * source, read as metadata only. A failed policy fails the build after the
 * reports are written.
 *
 * <pre>
 * checkSchemaDrift {
 *     expectedSchemaFile = file("schema/expected.xml")
 *     dataSource {
 *         jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
 *         username = providers.environmentVariable('SQLAPP_DB_USER')
 *         password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
 *     }
 *     reportFile = layout.buildDirectory.file("reports/schema-drift.json")
 *     markdownReportFile = layout.buildDirectory.file("reports/schema-drift.md")
 * }
 * </pre>
 *
 * Alternatively set {@code configFile}; a setting given both ways is an error.
 * Connection settings always come from the task's data source.
 */
@DisableCachingByDefault(because = "Reports are review evidence and the task fails on policy results")
public abstract class CheckSchemaDriftTask extends AbstractDbTask<CheckSchemaDriftCommand>
		implements OptionalDataSourceTaskProperty {

	public CheckSchemaDriftTask() {
		getSarifBaseDirectory().convention(getProject().getRootProject().getLayout().getProjectDirectory());
	}

	public void call(final Action<CheckSchemaDriftTask> action) {
		action.execute(this);
	}

	/** YAML configuration; excludes the other file and policy settings. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getConfigFile();

	/** Expected Schema XML, the contract. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getExpectedSchemaFile();

	/** Actual Schema XML snapshot; leave unset to read the data source. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getActualSchemaFile();

	/** YAML policy with severity overrides, suppressions and failure conditions. */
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

	/** SARIF 2.1.0 report for CI such as GitHub code scanning. */
	@OutputFile
	@Optional
	public abstract RegularFileProperty getSarifReportFile();

	/**
	 * Directory that the SARIF artifact paths are relative to; the root project
	 * directory by default, usually the repository root.
	 */
	@Internal
	public abstract DirectoryProperty getSarifBaseDirectory();

	/** The SARIF base directory as a tracked value, since it changes the report. */
	@Input
	@Optional
	public Provider<String> getSarifBasePath() {
		return getSarifBaseDirectory().map(directory -> directory.getAsFile().getAbsolutePath());
	}

	/** Database product, needed only when an input does not record it. */
	@Input
	@Optional
	public abstract Property<String> getDatabaseProduct();

	/** Database version, needed only when an input does not record it. */
	@Input
	@Optional
	public abstract Property<String> getDatabaseVersion();

	/**
	 * INFO, WARNING, ERROR or NONE; ERROR when neither this nor the policy sets it.
	 */
	@Input
	@Optional
	public abstract Property<String> getFailOnSeverity();

	/**
	 * Fails on an indeterminate outcome; false when neither this nor the policy
	 * sets it.
	 */
	@Input
	@Optional
	public abstract Property<Boolean> getFailOnIndeterminate();

	@Override
	protected CheckSchemaDriftCommand createCommand() {
		return new CheckSchemaDriftCommand();
	}

	@Override
	protected void beforeRun(final CheckSchemaDriftCommand command) {
		if (getConfigFile().isPresent()) {
			command.setConfigFile(getConfigFile().get().getAsFile());
		}
		if (getExpectedSchemaFile().isPresent()) {
			command.setExpectedSchemaFile(getExpectedSchemaFile().get().getAsFile());
		}
		if (getActualSchemaFile().isPresent()) {
			command.setActualSchemaFile(getActualSchemaFile().get().getAsFile());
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
		if (getSarifReportFile().isPresent()) {
			command.setSarifReportFile(getSarifReportFile().get().getAsFile());
		}
		if (getSarifBaseDirectory().isPresent()) {
			command.setSarifBaseDirectory(getSarifBaseDirectory().get().getAsFile());
		}
		if (getDatabaseProduct().isPresent()) {
			command.setDatabaseProduct(getDatabaseProduct().get());
		}
		if (getDatabaseVersion().isPresent()) {
			command.setDatabaseVersion(getDatabaseVersion().get());
		}
		if (getFailOnSeverity().isPresent()) {
			command.setFailOnSeverity(getFailOnSeverity().get());
		}
		if (getFailOnIndeterminate().isPresent()) {
			command.setFailOnIndeterminate(getFailOnIndeterminate().get());
		}
	}
}
