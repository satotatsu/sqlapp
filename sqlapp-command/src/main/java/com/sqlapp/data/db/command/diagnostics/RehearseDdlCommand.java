/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import javax.xml.stream.XMLStreamException;

import com.sqlapp.data.db.command.AbstractDataSourceCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.util.SqlSplitter;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.diagnostics.FingerprintBuilder;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsal;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalException;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions.RehearsalStatement;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult;
import com.sqlapp.data.schemas.diagnostics.DdlRiskInputException;

import lombok.Getter;
import lombok.Setter;

/**
 * Rehearses a migration on an empty, disposable database: creates the schema
 * of {@link #getBeforeSchemaFile() beforeSchemaFile}, runs the generated diff
 * SQL (or {@link #getSqlFiles() sqlFiles}), reads the database back, compares
 * it with {@link #getAfterSchemaFile() afterSchemaFile} and drops what it
 * created.
 * <p>
 * The {@link #getDataSource() data source} is used only with
 * {@link #isRehearsalEnabled() rehearsalEnabled}; every schema of the inputs
 * must be empty or missing there, and objects that the rehearsal did not create
 * are never dropped. The reports are written before the command fails. A failed
 * rehearsal throws a {@link DdlRehearsalCommandException} of kind
 * {@link FailureKind#POLICY_FAILED} that carries the result.
 * </p>
 */
@Getter
@Setter
public class RehearseDdlCommand extends AbstractDataSourceCommand {
	/** Schema XML before the change. */
	private File beforeSchemaFile;
	/** Schema XML after the change. */
	private File afterSchemaFile;
	/** Hand-written migration files to rehearse instead of the generated diff. */
	private List<File> sqlFiles = new ArrayList<>();
	/** Confirms that the data source is a disposable rehearsal database. */
	private boolean rehearsalEnabled;
	/** Keeps the created objects for inspection instead of dropping them. */
	private boolean keepObjects;
	/** Fails when the schema before the change cannot be created. */
	private boolean failOnIndeterminate;
	/** Timeout of each statement in seconds, or {@code null}. */
	private Integer statementTimeoutSeconds;
	/** YAML policy file of the comparison, with the keys of {@code policy}. */
	private File policyFile;
	/** JSON report to write, or {@code null}. */
	private File reportFile;
	/** Markdown report to write, or {@code null}. */
	private File markdownReportFile;
	/** Schema XML of the database after the migration, or {@code null}. */
	private File normalizedSchemaFile;

	/** Result of the last completed run, or {@code null}. */
	private DdlRehearsalResult result;

	@Override
	protected void doRun() {
		result = null;
		final Instant generatedAt = Instant.now();
		DdlRehearsalReport.Inputs inputs = DdlRehearsalReport.Inputs.NONE;
		String stage = "configuration";
		try {
			checkConfiguration();
			stage = "input";
			inputs = inputs();
			final DbCommonObject<?> before = read(beforeSchemaFile);
			final DbCommonObject<?> after = read(afterSchemaFile);
			DiagnosticPolicy policy = DiagnosticPolicy.DEFAULT;
			if (policyFile != null) {
				policy = DdlRiskConfigurationFile.readPolicy(policyFile).policy();
			}
			DdlRehearsalOptions options = DdlRehearsalOptions.of(getDataSource()).withDriftPolicy(policy)
					.withKeepObjects(keepObjects).withFailOnIndeterminate(failOnIndeterminate)
					.withStatementTimeoutSeconds(statementTimeoutSeconds);
			if (!sqlFiles.isEmpty()) {
				options = options.withStatements(statements());
			}
			stage = "rehearsal";
			final DdlRehearsalResult rehearsed = DdlRehearsal.run(before, after, options);
			stage = "report";
			if (reportFile != null) {
				DiagnoseDdlRiskCommand.write(reportFile, DdlRehearsalReport.toJson(rehearsed, inputs, generatedAt));
			}
			if (markdownReportFile != null) {
				DiagnoseDdlRiskCommand.write(markdownReportFile, DdlRehearsalReport.toMarkdown(rehearsed));
			}
			if (normalizedSchemaFile != null && rehearsed.normalized() != null) {
				writeXml(rehearsed.normalized(), normalizedSchemaFile);
			}
			info(DdlRehearsalReport.toText(rehearsed));
			result = rehearsed;
		} catch (final DiagnosticConfigurationException e) {
			throw failure(FailureKind.CONFIGURATION_ERROR, stage, e, inputs, generatedAt);
		} catch (final DdlRiskInputException e) {
			throw failure(FailureKind.INPUT_ERROR, stage, e, inputs, generatedAt);
		} catch (final DdlRehearsalException e) {
			throw failure(FailureKind.DATABASE_ERROR, stage, e, inputs, generatedAt);
		} catch (final DdlRiskFileException e) {
			throw failure("report".equals(stage) ? FailureKind.IO_ERROR : FailureKind.INPUT_ERROR, stage, e, inputs,
					generatedAt);
		} catch (final RuntimeException e) {
			throw failure("input".equals(stage) ? FailureKind.INPUT_ERROR : FailureKind.INTERNAL_ERROR, stage, e,
					inputs, generatedAt);
		}
		if (!result.policyPassed()) {
			throw new DdlRehearsalCommandException(FailureKind.POLICY_FAILED,
					"DDL rehearsal " + result.status() + ": " + result.reason(), result, null);
		}
	}

	private void checkConfiguration() {
		if (beforeSchemaFile == null || afterSchemaFile == null) {
			throw new DiagnosticConfigurationException("Set beforeSchemaFile and afterSchemaFile.");
		}
		if (getDataSource() == null) {
			throw new DiagnosticConfigurationException("Set a data source of an empty, disposable rehearsal database.");
		}
		if (!rehearsalEnabled) {
			throw new DiagnosticConfigurationException("A rehearsal runs DDL on the data source; set rehearsalEnabled "
					+ "to confirm that it is an empty, disposable database.");
		}
		final List<File> outputs = new ArrayList<>();
		for (final File file : new File[] { reportFile, markdownReportFile, normalizedSchemaFile }) {
			if (file != null) {
				outputs.add(file.getAbsoluteFile());
			}
		}
		final List<File> all = new ArrayList<>(List.of(beforeSchemaFile.getAbsoluteFile(),
				afterSchemaFile.getAbsoluteFile()));
		sqlFiles.forEach(file -> all.add(file.getAbsoluteFile()));
		if (policyFile != null) {
			all.add(policyFile.getAbsoluteFile());
		}
		for (final File output : outputs) {
			if (all.contains(output)) {
				throw new DiagnosticConfigurationException("An output file must not be an input file: " + output);
			}
			all.add(output);
		}
	}

	private DdlRehearsalReport.Inputs inputs() {
		final List<File> files = new ArrayList<>();
		final List<String> hashes = new ArrayList<>();
		for (final File file : sqlFiles) {
			files.add(file.getAbsoluteFile());
			hashes.add(sha256(file));
		}
		return new DdlRehearsalReport.Inputs(beforeSchemaFile.getAbsoluteFile(), sha256(beforeSchemaFile),
				afterSchemaFile.getAbsoluteFile(), sha256(afterSchemaFile), files, hashes);
	}

	/** Splits the SQL files with the dialect of the rehearsal database. */
	private List<RehearsalStatement> statements() {
		final Dialect[] dialect = new Dialect[1];
		try (var connection = getDataSource().getConnection()) {
			dialect[0] = DialectResolver.getInstance().getDialect(connection);
		} catch (final SQLException e) {
			throw new DdlRehearsalException("The rehearsal cannot connect: " + e.getMessage(), e);
		}
		final SqlSplitter splitter = new SqlSplitter(dialect[0]);
		final List<RehearsalStatement> result = new ArrayList<>();
		for (final File file : sqlFiles) {
			final String text;
			try {
				text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
			} catch (final IOException e) {
				throw new DdlRiskFileException("SQL file cannot be read: " + file + ": " + e.getMessage(), e);
			}
			int index = 1;
			for (final SqlSplitter.SplitResult split : splitter.parse(text)) {
				if (split.getTextType() == SqlSplitter.TextType.SQL && split.getText() != null
						&& !split.getText().isBlank()) {
					result.add(new RehearsalStatement(file.getName() + "#" + index++, split.getText().strip()));
				}
			}
		}
		return result;
	}

	private DdlRehearsalCommandException failure(final FailureKind kind, final String stage,
			final RuntimeException e, final DdlRehearsalReport.Inputs inputs, final Instant generatedAt) {
		final DdlRehearsalCommandException failure = new DdlRehearsalCommandException(kind,
				"DDL rehearsal failed (" + kind + ", " + stage + "): " + e.getMessage(), null, e);
		if (reportFile != null && kind != FailureKind.IO_ERROR && !"configuration".equals(stage)) {
			try {
				DiagnoseDdlRiskCommand.write(reportFile,
						DdlRehearsalReport.failureJson(kind, stage, e.getMessage(), inputs, generatedAt));
			} catch (final RuntimeException writeFailure) {
				failure.addSuppressed(writeFailure);
			}
		}
		return failure;
	}

	private static String sha256(final File file) {
		try {
			return FingerprintBuilder.sha256(Files.readAllBytes(file.toPath()));
		} catch (final IOException e) {
			throw new DdlRiskFileException("Input file cannot be read: " + file + ": " + e.getMessage(), e);
		}
	}

	private static DbCommonObject<?> read(final File file) {
		try {
			return SchemaUtils.readXml(file);
		} catch (final IOException e) {
			throw new DdlRiskFileException("Schema XML cannot be read: " + file + ": " + e.getMessage(), e);
		} catch (final RuntimeException e) {
			throw new DdlRiskInputException("Schema XML cannot be parsed: " + file + ": " + e.getMessage());
		}
	}

	private static void writeXml(final DbCommonObject<?> object, final File file) {
		try {
			final File parent = file.getAbsoluteFile().getParentFile();
			if (parent != null) {
				Files.createDirectories(parent.toPath());
			}
			if (object instanceof Catalog catalog) {
				catalog.writeXml(file);
			} else {
				((Schema) object).writeXml(file);
			}
		} catch (final IOException | XMLStreamException e) {
			throw new DdlRiskFileException("Normalized schema cannot be written: " + file + ": " + e.getMessage(), e);
		}
	}
}
