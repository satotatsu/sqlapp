/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.command.AbstractDataSourceCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.metadata.SchemaReader;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.diagnostics.FingerprintBuilder;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.diagnostics.DdlRiskInputException;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftAnalyzer;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftOptions;
import com.sqlapp.data.schemas.diagnostics.SchemaDriftResult;
import com.sqlapp.util.DbUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Checks whether a database still matches its expected Schema XML. The actual
 * side is either a Schema XML snapshot ({@link #getActualSchemaFile()
 * actualSchemaFile}) or, when no actual file is set, the metadata of the
 * database of the {@link #getDataSource() data source}. Only metadata is read;
 * no data is read and no DDL or DML is run. Live reading needs an expected
 * {@link Catalog} or {@link Schema}; for a single table use an actual file.
 * <p>
 * Either set {@link #getConfigFile() configFile}, or set
 * {@link #getExpectedSchemaFile() expectedSchemaFile} with optional settings; a
 * setting given both ways is an error. Connection settings are never read from
 * the configuration file. The reports are written before the command fails. A
 * failed policy throws a {@link SchemaDriftCommandException} of kind
 * {@link FailureKind#POLICY_FAILED} that carries the result; a connection or
 * read failure is an {@link FailureKind#INPUT_ERROR}, never an indeterminate
 * outcome.
 * </p>
 */
@Getter
@Setter
public class CheckSchemaDriftCommand extends AbstractDataSourceCommand {
	/** YAML configuration; see {@link SchemaDriftConfigurationFile}. */
	private File configFile;
	/** Expected Schema XML, the contract. */
	private File expectedSchemaFile;
	/** Actual Schema XML; leave unset to read the data source. */
	private File actualSchemaFile;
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
	/** Database product, needed only when an input does not record it. */
	private String databaseProduct;
	/** Database version, needed only when an input does not record it. */
	private String databaseVersion;
	/** INFO, WARNING, ERROR or NONE; conflicts with the same policy setting. */
	private String failOnSeverity;
	/**
	 * Fails on an indeterminate outcome; conflicts with the same policy setting.
	 */
	private Boolean failOnIndeterminate;

	/** Result of the last completed run, or {@code null}. */
	private SchemaDriftResult result;

	@Override
	protected void doRun() {
		result = null;
		final Instant generatedAt = Instant.now();
		Settings settings = null;
		SchemaDriftReport.Inputs inputs = SchemaDriftReport.Inputs.NONE;
		String stage = "configuration";
		try {
			settings = settings();
			checkOutputs(settings);
			stage = "input";
			inputs = fileInputs(settings);
			final DbCommonObject<?> expected = read(settings.expected());
			final DbCommonObject<?> actual;
			if (settings.actual() != null) {
				actual = read(settings.actual());
			} else {
				final Instant readAt = Instant.now();
				actual = readDatabase(expected);
				inputs = new SchemaDriftReport.Inputs(inputs.expectedSchemaFile(), inputs.expectedSha256(), null, null,
						inputs.configurationFile(), inputs.configurationSha256(), SchemaDriftReport.SOURCE_DATABASE,
						readAt.toString());
			}
			stage = "check";
			final SchemaDriftOptions options = SchemaDriftOptions.defaults().withPolicy(settings.policy())
					.withDatabase(settings.product(), settings.version()).withInputNotes(settings.inputNotes());
			final SchemaDriftResult checked = SchemaDriftAnalyzer.analyze(expected, actual, options);
			stage = "report";
			if (settings.report() != null) {
				DiagnoseDdlRiskCommand.write(settings.report(), SchemaDriftReport.toJson(checked, inputs, generatedAt));
			}
			if (settings.markdown() != null) {
				DiagnoseDdlRiskCommand.write(settings.markdown(), SchemaDriftReport.toMarkdown(checked));
			}
			if (settings.sarif() != null) {
				DiagnoseDdlRiskCommand.write(settings.sarif(), SarifReport.toSarif(checked, settings.expected(),
						DiagnoseDdlRiskCommand.sarifBase(sarifBaseDirectory)));
			}
			info(SchemaDriftReport.toText(checked));
			result = checked;
		} catch (final DiagnosticConfigurationException e) {
			throw failure(FailureKind.CONFIGURATION_ERROR, stage, e, settings, inputs, generatedAt);
		} catch (final DdlRiskInputException e) {
			throw failure(FailureKind.INPUT_ERROR, stage, e, settings, inputs, generatedAt);
		} catch (final DdlRiskFileException e) {
			throw failure("report".equals(stage) ? FailureKind.IO_ERROR : FailureKind.INPUT_ERROR, stage, e, settings,
					inputs, generatedAt);
		} catch (final RuntimeException e) {
			throw failure("input".equals(stage) ? FailureKind.INPUT_ERROR : FailureKind.INTERNAL_ERROR, stage, e,
					settings, inputs, generatedAt);
		}
		if (!result.policyPassed()) {
			throw new SchemaDriftCommandException(FailureKind.POLICY_FAILED,
					"Schema drift policy failed: " + String.join("; ", result.policyResult().reasons()), result, null);
		}
	}

	private SchemaDriftCommandException failure(final FailureKind kind, final String stage, final RuntimeException e,
			final Settings settings, final SchemaDriftReport.Inputs inputs, final Instant generatedAt) {
		final SchemaDriftCommandException failure = new SchemaDriftCommandException(kind,
				"Schema drift check failed (" + kind + ", " + stage + "): " + e.getMessage(), null, e);
		final File report = settings != null ? settings.report() : reportFile;
		if (report != null && kind != FailureKind.IO_ERROR && !conflictsWithInputs(report, settings)) {
			try {
				DiagnoseDdlRiskCommand.write(report,
						SchemaDriftReport.failureJson(kind, stage, e.getMessage(), inputs, generatedAt));
			} catch (final RuntimeException writeFailure) {
				failure.addSuppressed(writeFailure);
			}
		}
		return failure;
	}

	// ------------------------------------------------------------------ settings

	private record Settings(File expected, File actual, File report, File markdown, File sarif, String product,
			String version, DiagnosticPolicy policy, List<String> inputNotes, File config, File policyFile) {
	}

	private Settings settings() {
		final Settings settings = configFile != null ? fromConfigFile() : fromProperties();
		if (settings.actual() != null && getDataSource() != null) {
			throw new DiagnosticConfigurationException(
					"Set either actualSchemaFile or a data source for the actual database, not both.");
		}
		if (settings.actual() == null && getDataSource() == null) {
			throw new DiagnosticConfigurationException(
					"Set actualSchemaFile, or a data source to read the actual database.");
		}
		return settings;
	}

	private Settings fromConfigFile() {
		final List<String> duplicates = new ArrayList<>();
		addIfSet(duplicates, "expectedSchemaFile", expectedSchemaFile);
		addIfSet(duplicates, "actualSchemaFile", actualSchemaFile);
		addIfSet(duplicates, "policyFile", policyFile);
		addIfSet(duplicates, "reportFile", reportFile);
		addIfSet(duplicates, "markdownReportFile", markdownReportFile);
		addIfSet(duplicates, "sarifReportFile", sarifReportFile);
		addIfSet(duplicates, "databaseProduct", databaseProduct);
		addIfSet(duplicates, "databaseVersion", databaseVersion);
		addIfSet(duplicates, "failOnSeverity", failOnSeverity);
		addIfSet(duplicates, "failOnIndeterminate", failOnIndeterminate);
		if (!duplicates.isEmpty()) {
			throw new DiagnosticConfigurationException("Set either configFile or " + String.join(", ", duplicates)
					+ ", not both: settings are not merged.");
		}
		final SchemaDriftConfigurationFile.Configuration configuration = SchemaDriftConfigurationFile.read(configFile);
		return new Settings(configuration.expectedSchemaFile(), configuration.actualSchemaFile(),
				configuration.reportFile(), configuration.markdownReportFile(), configuration.sarifReportFile(),
				configuration.databaseProduct(), configuration.databaseVersion(), configuration.policy(),
				configuration.inputNotes(), configFile.getAbsoluteFile(), null);
	}

	private Settings fromProperties() {
		if (expectedSchemaFile == null) {
			throw new DiagnosticConfigurationException("Set configFile or expectedSchemaFile.");
		}
		DiagnosticPolicy policy = DiagnosticPolicy.DEFAULT;
		boolean thresholdInFile = false;
		boolean indeterminateInFile = false;
		if (policyFile != null) {
			final DdlRiskConfigurationFile.PolicySettings fromFile = DdlRiskConfigurationFile.readPolicy(policyFile);
			policy = fromFile.policy();
			thresholdInFile = fromFile.failOnSeveritySet();
			indeterminateInFile = fromFile.failOnIndeterminateSet();
		}
		if (failOnSeverity != null && thresholdInFile) {
			throw new DiagnosticConfigurationException(
					"failOnSeverity is set both in policyFile and on the command; set it once.");
		}
		if (failOnIndeterminate != null && indeterminateInFile) {
			throw new DiagnosticConfigurationException(
					"failOnIndeterminate is set both in policyFile and on the command; set it once.");
		}
		if (failOnSeverity != null || failOnIndeterminate != null) {
			policy = new DiagnosticPolicy(
					failOnSeverity != null ? DdlRiskConfigurationFile.threshold(failOnSeverity)
							: policy.failOnSeverity(),
					failOnIndeterminate != null ? failOnIndeterminate : policy.failOnIndeterminate(),
					policy.ruleSeverities(), policy.suppressions());
		}
		return new Settings(expectedSchemaFile.getAbsoluteFile(), absolute(actualSchemaFile), absolute(reportFile),
				absolute(markdownReportFile), absolute(sarifReportFile), databaseProduct, databaseVersion, policy,
				List.of(), null, absolute(policyFile));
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
		for (final File file : new File[] { settings.expected(), settings.actual(), settings.config(),
				settings.policyFile() }) {
			if (file != null) {
				inputs.add(normalize(file));
			}
		}
		DiagnoseDdlRiskCommand.checkOutputFiles(inputs,
				DiagnoseDdlRiskCommand.outputs(settings.report(), settings.markdown(), settings.sarif()));
	}

	private static boolean conflictsWithInputs(final File report, final Settings settings) {
		if (settings == null) {
			return false;
		}
		try {
			checkOutputs(new Settings(settings.expected(), settings.actual(), report, null, null, null, null, null,
					List.of(), settings.config(), settings.policyFile()));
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

	// ------------------------------------------------------------------ inputs

	private static SchemaDriftReport.Inputs fileInputs(final Settings settings) {
		return new SchemaDriftReport.Inputs(settings.expected(), sha256(settings.expected()), settings.actual(),
				settings.actual() == null ? null : sha256(settings.actual()), settings.config(),
				settings.config() == null ? null : sha256(settings.config()),
				settings.actual() == null ? null : SchemaDriftReport.SOURCE_FILE, null);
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
	 * Reads the schemas of the expected input from the database: only those
	 * schemas, and only their metadata.
	 */
	private DbCommonObject<?> readDatabase(final DbCommonObject<?> expected) {
		if (!(expected instanceof Catalog || expected instanceof Schema)) {
			throw new DiagnosticConfigurationException(
					"Reading the actual database needs an expected Catalog or " + "Schema XML; the expected input is a "
							+ expected.getClass().getSimpleName() + ". Use actualSchemaFile for it.");
		}
		final DbCommonObject<?>[] holder = new DbCommonObject<?>[1];
		executeNoTranAndClose(getDataSource(), connection -> {
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			final ProductVersionInfo product = DbUtils.getProductVersionInfo(connection);
			if (expected instanceof Schema schema) {
				Schema read = readSchema(connection, dialect, schema.getCatalogName(), schema.getName());
				if (read == null) {
					// Every expected object is then reported as missing.
					read = new Schema(schema.getName());
					read.setProductName(product.getName());
					read.setProductMajorVersion(product.getMajorVersion());
					read.setProductMinorVersion(product.getMinorVersion());
					read.setProductRevision(product.getRevision());
				}
				holder[0] = read;
			} else {
				final Catalog catalog = (Catalog) expected;
				final Catalog actual = new Catalog(catalog.getName());
				actual.setProductName(product.getName());
				actual.setProductMajorVersion(product.getMajorVersion());
				actual.setProductMinorVersion(product.getMinorVersion());
				actual.setProductRevision(product.getRevision());
				for (final Schema schema : catalog.getSchemas()) {
					final Schema read = readSchema(connection, dialect, catalog.getName(), schema.getName());
					if (read != null) {
						// A schema the database does not have is reported as missing.
						actual.getSchemas().add(read);
					}
				}
				holder[0] = actual;
			}
		});
		if (holder[0] == null) {
			throw new DdlRiskInputException("The actual database could not be read.");
		}
		return holder[0];
	}

	/**
	 * Reads one schema, or returns {@code null} when the database does not have it.
	 */
	private static Schema readSchema(final Connection connection, final Dialect dialect, final String catalogName,
			final String schemaName) throws SQLException {
		final SchemaReader reader = dialect.getCatalogReader().getSchemaReader();
		reader.setCatalogName(catalogName != null ? catalogName : connection.getCatalog());
		reader.setSchemaName(schemaName != null ? schemaName : connection.getSchema());
		final List<Schema> schemas = reader.getAllFull(connection);
		return schemas.isEmpty() ? null : schemas.getFirst();
	}
}
