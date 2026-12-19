/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import java.io.File;
import java.util.List;
import java.util.concurrent.Callable;

import org.gradle.api.Action;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.javaschema.GenerateJavaSchemaCommand;

/**
 * Compiles annotated Java classes to Schema XML and the SQL that changes the
 * baseline to it. No database is contacted and nothing is executed.
 *
 * <pre>
 * generateJavaSchema {
 *     classNames = ["com.example.Employee", "com.example.Department"]
 *     baselineFile = file("schema/current.xml")
 *     managedScopeFile = file("schema/managed-scope.yaml")
 * }
 * </pre>
 *
 * The classes are read from the output of the {@code main} source set; add
 * others with {@code runtimeClasspath.from(sourceSets.schema.output)}.
 */
@DisableCachingByDefault(because = "The output is review evidence and cheap to create")
public abstract class GenerateJavaSchemaTask extends AbstractTask<GenerateJavaSchemaCommand> {

	public GenerateJavaSchemaTask() {
		getOutputDirectory().convention(getProject().getLayout().getBuildDirectory().dir("java-schema"));
		getCompleteScope().convention(false);
		final SourceSetContainer sourceSets = getProject().getExtensions().findByType(SourceSetContainer.class);
		final SourceSet main = sourceSets == null ? null : sourceSets.findByName(SourceSet.MAIN_SOURCE_SET_NAME);
		if (main != null) {
			final Callable<Object> output = main::getOutput;
			getRuntimeClasspath().from(output);
		}
	}

	public void call(final Action<GenerateJavaSchemaTask> action) {
		action.execute(this);
	}

	/** Names of the annotated classes. */
	@Input
	public abstract ListProperty<String> getClassNames();

	/** Schema XML of the current database; not set for a new database. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getBaselineFile();

	/** {@code managed-scope.yaml} kept from the previous run. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getManagedScopeFile();

	/** Schema XML files that complete the declarations. */
	@InputFiles
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract ConfigurableFileCollection getSupplementFiles();

	/** YAML file of explicit drops. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getDropsFile();

	/** YAML file of column renames, the same as for {@code generateDiffSql}. */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getColumnRenamesFile();

	/** Drops managed objects that are no longer declared; false by default. */
	@Input
	public abstract Property<Boolean> getCompleteScope();

	/** Schema of tables that name none. */
	@Input
	@Optional
	public abstract Property<String> getDefaultSchema();

	/**
	 * LOWER (default) or UPPER, for new names that follow the naming convention.
	 */
	@Input
	@Optional
	public abstract Property<String> getNameCase();

	/** Database product, needed when the baseline does not record it. */
	@Input
	@Optional
	public abstract Property<String> getDatabaseProduct();

	/** Database version, needed when the baseline does not record it. */
	@Input
	@Optional
	public abstract Property<String> getDatabaseVersion();

	/** Output directory; {@code build/java-schema} by default. */
	@OutputDirectory
	public abstract DirectoryProperty getOutputDirectory();

	@Override
	protected GenerateJavaSchemaCommand createCommand() {
		return new GenerateJavaSchemaCommand();
	}

	@Override
	protected void beforeRun(final GenerateJavaSchemaCommand command) {
		command.setClassNames(getClassNames().get());
		command.setBaselineFile(file(getBaselineFile()));
		command.setManagedScopeFile(file(getManagedScopeFile()));
		command.setSupplementFiles(List.copyOf(getSupplementFiles().getFiles()));
		command.setDropsFile(file(getDropsFile()));
		command.setColumnRenamesFile(file(getColumnRenamesFile()));
		command.setCompleteScope(getCompleteScope().get());
		command.setDefaultSchema(getDefaultSchema().getOrNull());
		command.setNameCase(getNameCase().getOrNull());
		command.setDatabaseProduct(getDatabaseProduct().getOrNull());
		command.setDatabaseVersion(getDatabaseVersion().getOrNull());
		command.setOutputDirectory(getOutputDirectory().get().getAsFile());
	}

	private static File file(final RegularFileProperty property) {
		return property.isPresent() ? property.get().getAsFile() : null;
	}
}
