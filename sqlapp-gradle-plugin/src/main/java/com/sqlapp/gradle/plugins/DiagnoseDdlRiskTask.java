/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import org.gradle.api.Action;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.diagnostics.DiagnoseDdlRiskCommand;
import com.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;

/**
 * Diagnoses the DDL risks between two Schema XML files without a database
 * connection. A failed policy fails the build after the reports are written.
 *
 * <pre>
 * diagnoseDdlRisk {
 *     beforeSchemaFile = file("schema/before.xml")
 *     afterSchemaFile = file("schema/after.xml")
 *     reportFile = layout.buildDirectory.file("reports/ddl-risk.json")
 *     markdownReportFile = layout.buildDirectory.file("reports/ddl-risk.md")
 * }
 * </pre>
 *
 * Alternatively set only {@code configFile}; a setting given both ways is an
 * error.
 * <p>
 * Live-data checks are opt-in: configure {@code dataSource} for the database
 * before the change and set {@code liveDataEnabled = true} (or
 * {@code liveData.enabled} in the configuration file). Only counting queries
 * are run.
 * </p>
 */
@DisableCachingByDefault(because = "Reports are review evidence and the task fails on policy results")
public abstract class DiagnoseDdlRiskTask extends AbstractTask<DiagnoseDdlRiskCommand>
		implements OptionalDataSourceTaskProperty {

	public DiagnoseDdlRiskTask() {
		getSarifBaseDirectory().convention(getProject().getRootProject().getLayout().getProjectDirectory());
		// The database is not a tracked input: with a data source the task always runs.
		getOutputs().upToDateWhen(task -> !((DiagnoseDdlRiskTask) task).getDataSource().isConfigured());
	}

	public void call(final Action<DiagnoseDdlRiskTask> action) {
		action.execute(this);
	}

	/** YAML configuration with every setting; excludes the other settings. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getConfigFile();

	/** Schema XML before the change. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getBeforeSchemaFile();

	/** Schema XML after the change. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getAfterSchemaFile();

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

	/** Database product, needed only when the Schema XML does not record it. */
	@Input
	@Optional
	public abstract Property<String> getDatabaseProduct();

	/** Database version, needed only when the Schema XML does not record it. */
	@Input
	@Optional
	public abstract Property<String> getDatabaseVersion();

	/**
	 * NONE (default), INFER or EXPLICIT; use the same value as the SQL generation.
	 */
	@Input
	@Optional
	public abstract Property<String> getColumnRenameDetection();

	/**
	 * Column rename declarations (YAML) for EXPLICIT; use the same file as the SQL
	 * generation.
	 */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getColumnRenamesFile();

	/**
	 * INFO, WARNING, ERROR or NONE; ERROR when neither this nor the policy sets it.
	 */
	@Input
	@Optional
	public abstract Property<String> getFailOnSeverity();

	/**
	 * Fails on an in-scope indeterminate outcome; false when neither this nor the
	 * policy sets it.
	 */
	@Input
	@Optional
	public abstract Property<Boolean> getFailOnIndeterminate();

	/**
	 * Fails on an unsuppressed finding whose live-data check failed; true when
	 * neither this nor the policy sets it.
	 */
	@Input
	@Optional
	public abstract Property<Boolean> getFailOnLiveDataFailure();

	/** Runs the live-data checks with {@code dataSource}. */
	@Input
	@Optional
	public abstract Property<Boolean> getLiveDataEnabled();

	/** Query timeout per live-data check in seconds. */
	@Input
	@Optional
	public abstract Property<Integer> getLiveDataQueryTimeoutSeconds();

	/** Hand-written SQL files, listed in the report as not analyzed. */
	@InputFiles
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract ConfigurableFileCollection getSqlFiles();

	@Override
	protected DiagnoseDdlRiskCommand createCommand() {
		return new DiagnoseDdlRiskCommand();
	}

	@Override
	protected void beforeRun(final DiagnoseDdlRiskCommand command) {
		if (getConfigFile().isPresent()) {
			command.setConfigFile(getConfigFile().get().getAsFile());
		}
		if (getBeforeSchemaFile().isPresent()) {
			command.setBeforeSchemaFile(getBeforeSchemaFile().get().getAsFile());
		}
		if (getAfterSchemaFile().isPresent()) {
			command.setAfterSchemaFile(getAfterSchemaFile().get().getAsFile());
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
		if (getColumnRenameDetection().isPresent()) {
			command.setColumnRenameDetection(getColumnRenameDetection().get());
		}
		if (getColumnRenamesFile().isPresent()) {
			command.setColumnRenamesFile(getColumnRenamesFile().get().getAsFile());
		}
		if (getFailOnSeverity().isPresent()) {
			command.setFailOnSeverity(getFailOnSeverity().get());
		}
		if (getFailOnIndeterminate().isPresent()) {
			command.setFailOnIndeterminate(getFailOnIndeterminate().get());
		}
		if (getFailOnLiveDataFailure().isPresent()) {
			command.setFailOnLiveDataFailure(getFailOnLiveDataFailure().get());
		}
		if (getLiveDataEnabled().isPresent()) {
			command.setLiveDataEnabled(getLiveDataEnabled().get());
		}
		if (getLiveDataQueryTimeoutSeconds().isPresent()) {
			command.setLiveDataQueryTimeoutSeconds(getLiveDataQueryTimeoutSeconds().get());
		}
		command.setSqlFiles(new java.util.ArrayList<>(getSqlFiles().getFiles()));
	}
}
