/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.command.AbstractDataSourceCommand;
import com.sqlapp.data.db.command.ColumnRenamesFile;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.diagnostics.FingerprintBuilder;
import com.sqlapp.data.schemas.ColumnRenameDeclarationException;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.EqualsHandler;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.diagnostics.DdlRiskAnalyzer;
import com.sqlapp.data.schemas.diagnostics.DdlRiskInputException;
import com.sqlapp.data.schemas.diagnostics.DdlRiskLiveDataException;
import com.sqlapp.data.schemas.diagnostics.LiveDataOptions;
import com.sqlapp.data.schemas.diagnostics.DdlRiskOptions;
import com.sqlapp.data.schemas.diagnostics.DdlRiskResult;

import lombok.Getter;
import lombok.Setter;

/**
 * Diagnoses the DDL risks between two Schema XML files without a database
 * connection. Either set {@link #getConfigFile() configFile}, or set
 * {@link #getBeforeSchemaFile() beforeSchemaFile} and
 * {@link #getAfterSchemaFile() afterSchemaFile} with optional settings; a
 * setting given both ways is an error rather than an override.
 * <p>
 * The reports are written before the command fails. A failed policy throws a
 * {@link DdlRiskCommandException} of kind {@link FailureKind#POLICY_FAILED}
 * that carries the result. Invalid configuration, broken input and write
 * failures are execution failures of other kinds; they never become an
 * indeterminate outcome. When possible, a failure report is written to
 * {@link #getReportFile()}.
 * </p>
 * <p>
 * Live-data checks are opt-in: set a {@link #getDataSource() dataSource} for
 * the database before the change and enable them with {@code liveData.enabled}
 * in the configuration file or {@link #getLiveDataEnabled() liveDataEnabled}. A
 * data source without that setting is a configuration error, so a connection is
 * never used by accident.
 * </p>
 */
@Getter
@Setter
public class DiagnoseDdlRiskCommand extends AbstractDataSourceCommand {
	/** YAML configuration; see {@link DdlRiskConfigurationFile}. */
	private File configFile;
	/** Schema XML before the change. */
	private File beforeSchemaFile;
	/** Schema XML after the change. */
	private File afterSchemaFile;
	/** YAML policy file with the keys of {@code policy} at its root. */
	private File policyFile;
	/** JSON report to write, or {@code null}. */
	private File reportFile;
	/** Markdown report to write, or {@code null}. */
	private File markdownReportFile;
	/** SARIF 2.1.0 report to write for CI, or {@code null}. */
	private File sarifReportFile;
	/**
	 * Directory that the SARIF artifact paths are relative to, usually the
	 * repository root; the working directory when not set. May be used with
	 * configFile.
	 */
	private File sarifBaseDirectory;
	/** Database product, needed only when the Schema XML does not record it. */
	private String databaseProduct;
	/** Database version, needed only when the Schema XML does not record it. */
	private String databaseVersion;
	/**
	 * NONE (default), INFER or EXPLICIT. Use the same value as the SQL generation,
	 * so that the diagnosed changes are the ones the generated SQL makes.
	 */
	private String columnRenameDetection;
	/**
	 * Column rename declarations (YAML) for EXPLICIT; use the same file as the SQL
	 * generation.
	 */
	private File columnRenamesFile;
	/**
	 * INFO, WARNING, ERROR or NONE; overrides nothing and conflicts with the same
	 * policy setting.
	 */
	private String failOnSeverity;
	/**
	 * Fails on an in-scope indeterminate outcome; conflicts with the same policy
	 * setting.
	 */
	private Boolean failOnIndeterminate;
	/**
	 * Fails on an unsuppressed finding whose live-data check failed (default true);
	 * conflicts with the same policy setting.
	 */
	private Boolean failOnLiveDataFailure;
	/** Runs the live-data checks with the data source; conflicts with liveData. */
	private Boolean liveDataEnabled;
	/** Query timeout per live-data check; conflicts with liveData. */
	private Integer liveDataQueryTimeoutSeconds;
	/** Hand-written SQL files to list as not analyzed. */
	private List<File> sqlFiles = new ArrayList<>();

	/** Result of the last completed run, or {@code null}. */
	private DdlRiskResult result;

	@Override
	protected void doRun() {
		result = null;
		final Instant generatedAt = Instant.now();
		Settings settings = null;
		DdlRiskReport.Inputs inputs = DdlRiskReport.Inputs.NONE;
		String stage = "configuration";
		try {
			settings = settings();
			checkOutputs(settings);
			stage = "input";
			inputs = inputs(settings);
			final DbCommonObject<?> before = read(settings.before());
			final DbCommonObject<?> after = read(settings.after());
			stage = "diagnostics";
			final EqualsHandler equalsHandler = renameHandler(settings);
			final DdlRiskOptions options = DdlRiskOptions.defaults().withPolicy(settings.policy())
					.withDatabase(settings.product(), settings.version()).withEqualsHandler(equalsHandler)
					.withSqlFiles(settings.sqlFiles().stream().map(File::getPath).toList())
					.withInputNotes(settings.inputNotes()).withLiveData(liveDataOptions(settings));
			final DdlRiskResult diagnosed = DdlRiskAnalyzer.analyze(before, after, options);
			stage = "report";
			if (settings.report() != null) {
				write(settings.report(), DdlRiskReport.toJson(diagnosed, inputs, generatedAt));
			}
			if (settings.markdown() != null) {
				write(settings.markdown(), DdlRiskReport.toMarkdown(diagnosed));
			}
			if (settings.sarif() != null) {
				write(settings.sarif(),
						SarifReport.toSarif(diagnosed, settings.after(), sarifBase(sarifBaseDirectory)));
			}
			info(DdlRiskReport.toText(diagnosed));
			result = diagnosed;
		} catch (final DiagnosticConfigurationException e) {
			throw failure(FailureKind.CONFIGURATION_ERROR, stage, e, settings, inputs, generatedAt);
		} catch (final DdlRiskLiveDataException e) {
			throw failure(FailureKind.DATABASE_ERROR, stage, e, settings, inputs, generatedAt);
		} catch (final DdlRiskInputException e) {
			throw failure(FailureKind.INPUT_ERROR, stage, e, settings, inputs, generatedAt);
		} catch (final DdlRiskFileException e) {
			throw failure("report".equals(stage) ? FailureKind.IO_ERROR : FailureKind.INPUT_ERROR, stage, e, settings,
					inputs, generatedAt);
		} catch (final RuntimeException e) {
			throw failure(FailureKind.INTERNAL_ERROR, stage, e, settings, inputs, generatedAt);
		} finally {
			if (getDataSource() != null && isCloseDataSource()
					&& getReleaseConnectionAndCloseDataSourceHandler() != null) {
				try {
					getReleaseConnectionAndCloseDataSourceHandler().accept(getDataSource(), null);
				} catch (final java.sql.SQLException e) {
					// The checks are complete; a failure to close does not change the result.
					warn("DataSource cannot be closed: " + e.getMessage());
				}
			}
		}
		if (!result.policyPassed()) {
			throw new DdlRiskCommandException(FailureKind.POLICY_FAILED,
					"DDL risk policy failed: " + String.join("; ", result.policyResult().reasons()), result, null);
		}
	}

	private LiveDataOptions liveDataOptions(final Settings settings) {
		final boolean enabled = settings.liveData() != null && settings.liveData().enabled();
		if (getDataSource() == null) {
			if (enabled) {
				throw new DiagnosticConfigurationException(
						"Live-data checks are enabled but no dataSource is set. Set the data source of the database "
								+ "before the change, or remove liveData.enabled.");
			}
			return null;
		}
		if (!enabled) {
			throw new DiagnosticConfigurationException("A dataSource is set but live-data checks are not enabled. "
					+ "Set liveData.enabled: true (or liveDataEnabled) to run them, or remove the dataSource.");
		}
		return new LiveDataOptions(getDataSource(), settings.liveData().queryTimeoutSeconds());
	}

	private DdlRiskCommandException failure(final FailureKind kind, final String stage, final RuntimeException e,
			final Settings settings, final DdlRiskReport.Inputs inputs, final Instant generatedAt) {
		final DdlRiskCommandException failure = new DdlRiskCommandException(kind,
				"DDL risk diagnostics failed (" + kind + ", " + stage + "): " + e.getMessage(), null, e);
		final File report = settings != null ? settings.report() : reportFile;
		if (report != null && kind != FailureKind.IO_ERROR && !conflictsWithInputs(report, settings)) {
			try {
				write(report, DdlRiskReport.failureJson(kind, stage, e.getMessage(), inputs, generatedAt));
			} catch (final RuntimeException writeFailure) {
				failure.addSuppressed(writeFailure);
			}
		}
		return failure;
	}

	// ------------------------------------------------------------------ settings

	private record Settings(File before, File after, File report, File markdown, File sarif, String product,
			String version, ColumnRenameDetection renames, File renamesFile, DiagnosticPolicy policy,
			List<File> sqlFiles, List<String> inputNotes, File config, File policyFile,
			DdlRiskConfigurationFile.LiveDataSettings liveData) {
	}

	private static EqualsHandler renameHandler(final Settings settings) {
		try {
			return ColumnRenamesFile.apply(new DefaultSchemaEqualsHandler(), settings.renames(),
					settings.renamesFile());
		} catch (final ColumnRenameDeclarationException e) {
			throw new DiagnosticConfigurationException(e.getMessage());
		} catch (final UncheckedIOException e) {
			throw new DdlRiskFileException(e.getMessage(), e.getCause());
		}
	}

	private Settings settings() {
		if (configFile != null) {
			final List<String> duplicates = new ArrayList<>();
			addIfSet(duplicates, "beforeSchemaFile", beforeSchemaFile);
			addIfSet(duplicates, "afterSchemaFile", afterSchemaFile);
			addIfSet(duplicates, "policyFile", policyFile);
			addIfSet(duplicates, "reportFile", reportFile);
			addIfSet(duplicates, "markdownReportFile", markdownReportFile);
			addIfSet(duplicates, "sarifReportFile", sarifReportFile);
			addIfSet(duplicates, "databaseProduct", databaseProduct);
			addIfSet(duplicates, "databaseVersion", databaseVersion);
			addIfSet(duplicates, "columnRenameDetection", columnRenameDetection);
			addIfSet(duplicates, "columnRenamesFile", columnRenamesFile);
			addIfSet(duplicates, "failOnSeverity", failOnSeverity);
			addIfSet(duplicates, "failOnIndeterminate", failOnIndeterminate);
			addIfSet(duplicates, "failOnLiveDataFailure", failOnLiveDataFailure);
			addIfSet(duplicates, "liveDataEnabled", liveDataEnabled);
			addIfSet(duplicates, "liveDataQueryTimeoutSeconds", liveDataQueryTimeoutSeconds);
			if (sqlFiles != null && !sqlFiles.isEmpty()) {
				duplicates.add("sqlFiles");
			}
			if (!duplicates.isEmpty()) {
				throw new DiagnosticConfigurationException("Set either configFile or " + String.join(", ", duplicates)
						+ ", not both: settings are not merged.");
			}
			final DdlRiskConfigurationFile.Configuration configuration = DdlRiskConfigurationFile.read(configFile);
			return new Settings(configuration.beforeSchemaFile(), configuration.afterSchemaFile(),
					configuration.reportFile(), configuration.markdownReportFile(), configuration.sarifReportFile(),
					configuration.databaseProduct(), configuration.databaseVersion(),
					configuration.columnRenameDetection(), configuration.columnRenamesFile(), configuration.policy(),
					configuration.sqlFiles(), configuration.inputNotes(), configFile.getAbsoluteFile(), null,
					configuration.liveData());
		}
		if (beforeSchemaFile == null || afterSchemaFile == null) {
			throw new DiagnosticConfigurationException("Set configFile, or both beforeSchemaFile and afterSchemaFile.");
		}
		DiagnosticPolicy policy = DiagnosticPolicy.DEFAULT;
		boolean thresholdInFile = false;
		boolean indeterminateInFile = false;
		boolean liveFailureInFile = false;
		if (policyFile != null) {
			final DdlRiskConfigurationFile.PolicySettings fromFile = DdlRiskConfigurationFile.readPolicy(policyFile);
			policy = fromFile.policy();
			thresholdInFile = fromFile.failOnSeveritySet();
			indeterminateInFile = fromFile.failOnIndeterminateSet();
			liveFailureInFile = fromFile.failOnLiveDataFailureSet();
		}
		if (failOnSeverity != null && thresholdInFile) {
			throw new DiagnosticConfigurationException(
					"failOnSeverity is set both in policyFile and on the command; set it once.");
		}
		if (failOnIndeterminate != null && indeterminateInFile) {
			throw new DiagnosticConfigurationException(
					"failOnIndeterminate is set both in policyFile and on the command; set it once.");
		}
		if (failOnLiveDataFailure != null && liveFailureInFile) {
			throw new DiagnosticConfigurationException(
					"failOnLiveDataFailure is set both in policyFile and on the command; set it once.");
		}
		if (failOnSeverity != null || failOnIndeterminate != null || failOnLiveDataFailure != null) {
			policy = new DiagnosticPolicy(
					failOnSeverity != null ? DdlRiskConfigurationFile.threshold(failOnSeverity)
							: policy.failOnSeverity(),
					failOnIndeterminate != null ? failOnIndeterminate : policy.failOnIndeterminate(),
					policy.ruleSeverities(), policy.suppressions(),
					failOnLiveDataFailure != null ? failOnLiveDataFailure : policy.failOnLiveDataFailure());
		}
		if (liveDataQueryTimeoutSeconds != null && !Boolean.TRUE.equals(liveDataEnabled)) {
			throw new DiagnosticConfigurationException("liveDataQueryTimeoutSeconds needs liveDataEnabled=true.");
		}
		final DdlRiskConfigurationFile.LiveDataSettings liveData = liveDataEnabled == null ? null
				: new DdlRiskConfigurationFile.LiveDataSettings(liveDataEnabled, liveDataQueryTimeoutSeconds);
		return new Settings(beforeSchemaFile.getAbsoluteFile(), afterSchemaFile.getAbsoluteFile(), absolute(reportFile),
				absolute(markdownReportFile), absolute(sarifReportFile), databaseProduct, databaseVersion,
				columnRenameDetection == null ? ColumnRenameDetection.NONE
						: DdlRiskConfigurationFile.renameDetection(columnRenameDetection),
				absolute(columnRenamesFile), policy,
				sqlFiles == null ? List.of() : sqlFiles.stream().map(File::getAbsoluteFile).toList(), List.of(), null,
				absolute(policyFile), liveData);
	}

	private static void addIfSet(final List<String> names, final String name, final Object value) {
		if (value != null) {
			names.add(name);
		}
	}

	private static File absolute(final File file) {
		return file == null ? null : file.getAbsoluteFile();
	}

	private static void checkOutputs(final Settings settings) {
		final Set<Path> inputs = new LinkedHashSet<>();
		for (final File file : new File[] { settings.before(), settings.after(), settings.config(),
				settings.policyFile(), settings.renamesFile() }) {
			if (file != null) {
				inputs.add(normalize(file));
			}
		}
		settings.sqlFiles().forEach(file -> inputs.add(normalize(file)));
		checkOutputFiles(inputs, outputs(settings.report(), settings.markdown(), settings.sarif()));
	}

	/**
	 * Fails when an output is an input or two outputs are the same file.
	 *
	 * @param inputs  normalized input paths
	 * @param outputs outputs by setting name; {@code null} values are skipped
	 */
	static void checkOutputFiles(final Set<Path> inputs, final java.util.Map<String, File> outputs) {
		final java.util.Map<Path, String> seen = new java.util.LinkedHashMap<>();
		for (final java.util.Map.Entry<String, File> entry : outputs.entrySet()) {
			if (entry.getValue() == null) {
				continue;
			}
			final Path path = normalize(entry.getValue());
			if (inputs.contains(path)) {
				throw new DiagnosticConfigurationException(
						entry.getKey() + " must not be an input file: " + entry.getValue());
			}
			final String other = seen.putIfAbsent(path, entry.getKey());
			if (other != null) {
				throw new DiagnosticConfigurationException(other + " and " + entry.getKey() + " must differ.");
			}
		}
	}

	static java.util.Map<String, File> outputs(final File report, final File markdown, final File sarif) {
		final java.util.Map<String, File> outputs = new java.util.LinkedHashMap<>();
		outputs.put("reportFile", report);
		outputs.put("markdownReportFile", markdown);
		outputs.put("sarifReportFile", sarif);
		return outputs;
	}

	static File sarifBase(final File sarifBaseDirectory) {
		return sarifBaseDirectory != null ? sarifBaseDirectory.getAbsoluteFile()
				: new File(System.getProperty("user.dir")).getAbsoluteFile();
	}

	private static boolean conflictsWithInputs(final File report, final Settings settings) {
		if (settings == null) {
			return false;
		}
		try {
			checkOutputs(new Settings(settings.before(), settings.after(), report, null, null, null, null, null,
					settings.renamesFile(), null, settings.sqlFiles(), List.of(), settings.config(),
					settings.policyFile(), null));
			return false;
		} catch (final DiagnosticConfigurationException e) {
			return true;
		}
	}

	private static Path normalize(final File file) {
		final Path path = file.getAbsoluteFile().toPath().normalize();
		try {
			return Files.exists(path) ? path.toRealPath() : path;
		} catch (final IOException e) {
			return path;
		}
	}

	// ------------------------------------------------------------------ files

	private static DdlRiskReport.Inputs inputs(final Settings settings) {
		return new DdlRiskReport.Inputs(settings.before(), sha256(settings.before()), settings.after(),
				sha256(settings.after()), settings.config(),
				settings.config() == null ? null : sha256(settings.config()), settings.policyFile(),
				settings.policyFile() == null ? null : sha256(settings.policyFile()), settings.renamesFile(),
				settings.renamesFile() == null ? null : sha256(settings.renamesFile()));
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

	/**
	 * Writes UTF-8 text to a temporary file beside the target and moves it into
	 * place.
	 */
	static void write(final File file, final String text) {
		final Path target = file.getAbsoluteFile().toPath();
		Path temporary = null;
		try {
			final Path parent = target.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			temporary = Files.createTempFile(parent, "." + target.getFileName(), ".tmp");
			Files.writeString(temporary, text, StandardCharsets.UTF_8);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (final AtomicMoveNotSupportedException e) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (final IOException e) {
			if (temporary != null) {
				try {
					Files.deleteIfExists(temporary);
				} catch (final IOException ignored) {
					e.addSuppressed(ignored);
				}
			}
			throw new DdlRiskFileException("Report cannot be written: " + file + ": " + e.getMessage(), e);
		}
	}
}
