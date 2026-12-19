/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.javaschema;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.stream.XMLStreamException;

import com.sqlapp.data.db.command.AbstractCommand;
import com.sqlapp.data.db.command.ColumnRenamesFile;
import com.sqlapp.data.db.command.GenerateDiffSqlCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.WriterSqlExecutor;
import com.sqlapp.data.diagnostics.FingerprintBuilder;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaCollection;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.jdbc.client.ManagedScope;
import com.sqlapp.jdbc.client.SchemaDeclaration;
import com.sqlapp.jdbc.client.SchemaDeclarationResult;
import com.sqlapp.jdbc.client.SchemaDrop;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Compiles annotated Java classes to Schema XML and the SQL that changes the
 * baseline to it. No database is contacted and nothing is executed: review the
 * output, then apply the SQL as a versioned migration.
 * <p>
 * The output directory receives {@value #CANDIDATE_FILE}, {@value #SCOPE_FILE},
 * {@value #SQL_FILE} and {@value #REPORT_FILE}. Equal inputs produce the same
 * bytes. Files are written only after every check passed.
 * </p>
 */
@Getter
@Setter
public class GenerateJavaSchemaCommand extends AbstractCommand {
	/** The desired schema. */
	public static final String CANDIDATE_FILE = "candidate-schema.xml";
	/** The managed scope to keep for the next run. */
	public static final String SCOPE_FILE = "managed-scope.yaml";
	/** SQL from the baseline to the candidate; empty without differences. */
	public static final String SQL_FILE = "schema-changes.sql";
	/** Fingerprints, resolved identities and notes. */
	public static final String REPORT_FILE = "java-schema-report.json";
	/** Artifact type of the JSON report. */
	public static final String ARTIFACT_TYPE = "sqlapp.java-schema-report";

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	/** Names of the annotated classes, on the context class loader. */
	private List<String> classNames = new ArrayList<>();
	/** Output directory. */
	private File outputDirectory;
	/** Schema XML of the current database; not set for a new database. */
	private File baselineFile;
	/** {@value #SCOPE_FILE} of the previous run; not set in the first run. */
	private File managedScopeFile;
	/** Schema XML files that complete the declarations. */
	private List<File> supplementFiles = new ArrayList<>();
	/** YAML file of explicit drops; see {@link JavaSchemaFiles}. */
	private File dropsFile;
	/** YAML file of column renames, the same as for the schema diff. */
	private File columnRenamesFile;
	/** Drops managed objects that are no longer declared. */
	private boolean completeScope;
	/**
	 * Schema of tables that name none. Without a baseline it is taken as existing,
	 * whereas the SQL creates any other schema.
	 */
	private String defaultSchema;
	/**
	 * LOWER (default) or UPPER, for new names that follow the naming convention.
	 */
	private String nameCase;
	/** Database product, needed when the baseline does not record it. */
	private String databaseProduct;
	/** Database version such as {@code 17} or {@code 8.4}. */
	private String databaseVersion;

	/** Result of the last run, or {@code null}. */
	@Setter(AccessLevel.NONE)
	private SchemaDeclarationResult result;

	@Override
	protected void doRun() {
		result = null;
		if (classNames == null || classNames.isEmpty()) {
			throw new CommandException("Set classNames to the annotated classes that declare the schema");
		}
		if (outputDirectory == null) {
			throw new CommandException("Set outputDirectory");
		}
		final Map<String, File> outputs = outputs();
		final DbCommonObject<?> baseline = baselineFile == null ? null : read(baselineFile);
		final ManagedScope previous = managedScopeFile == null ? ManagedScope.EMPTY
				: JavaSchemaFiles.readScope(managedScopeFile);
		final SchemaDeclaration declaration = declaration();
		final SchemaDeclarationResult compiled = declaration.compile(baseline, previous);
		final DbCommonObject<?> candidate = compiled.candidate();
		final Dialect dialect = dialect(candidate);
		final List<SqlOperation> operations = diff(baseline == null ? empty((Catalog) candidate) : baseline, candidate);

		final Map<String, String> texts = new LinkedHashMap<>();
		texts.put(CANDIDATE_FILE, xml(candidate));
		texts.put(SCOPE_FILE, JavaSchemaFiles.toYaml(compiled.managedScope()));
		texts.put(SQL_FILE, sql(operations));
		texts.put(REPORT_FILE, report(declaration, compiled, dialect, operations.size(), texts));
		write(outputs, texts);
		result = compiled;
		compiled.notes().forEach(note -> info(note));
		info(operations.size() + " SQL operations: " + outputs.get(SQL_FILE));
	}

	/** The outputs, which must not replace an input such as the kept scope. */
	private Map<String, File> outputs() {
		final Set<File> inputs = new LinkedHashSet<>();
		for (final File file : new File[] { baselineFile, managedScopeFile, dropsFile, columnRenamesFile }) {
			if (file != null) {
				inputs.add(normalize(file));
			}
		}
		supplementFiles.forEach(file -> inputs.add(normalize(file)));
		final Map<String, File> outputs = new LinkedHashMap<>();
		for (final String name : List.of(CANDIDATE_FILE, SCOPE_FILE, SQL_FILE, REPORT_FILE)) {
			final File file = normalize(new File(outputDirectory, name));
			if (inputs.contains(file)) {
				throw new CommandException("The output " + file + " would replace an input; use another"
						+ " outputDirectory and copy the file after the review");
			}
			outputs.put(name, file);
		}
		return outputs;
	}

	private static File normalize(final File file) {
		return file.toPath().toAbsolutePath().normalize().toFile();
	}

	private SchemaDeclaration declaration() {
		final SchemaDeclaration.Builder builder = SchemaDeclaration.builder();
		for (final String name : classNames) {
			try {
				builder.declare(Class.forName(name, false, Thread.currentThread().getContextClassLoader()));
			} catch (final ClassNotFoundException | LinkageError e) {
				throw new CommandException("Schema class " + name + " cannot be loaded: " + e
						+ "; compile it and put it on the class path", e);
			}
		}
		for (final File file : supplementFiles) {
			final DbCommonObject<?> supplement = read(file);
			if (supplement instanceof final Catalog catalog) {
				builder.supplement(catalog);
			} else if (supplement instanceof final Schema schema) {
				builder.supplement(schema);
			} else {
				((SchemaCollection) supplement).forEach(builder::supplement);
			}
		}
		if (dropsFile != null) {
			builder.drop(JavaSchemaFiles.readDrops(dropsFile).toArray(SchemaDrop[]::new));
		}
		if (columnRenamesFile != null) {
			builder.columnRenames(ColumnRenamesFile.read(columnRenamesFile));
		}
		if (completeScope) {
			builder.completeScope();
		}
		if (defaultSchema != null) {
			builder.defaultSchema(defaultSchema);
		}
		if (nameCase != null) {
			try {
				builder.nameCase(SchemaDeclaration.NameCase.valueOf(nameCase.strip().toUpperCase(Locale.ROOT)));
			} catch (final IllegalArgumentException e) {
				throw new CommandException("nameCase must be LOWER or UPPER: " + nameCase);
			}
		}
		if (databaseProduct == null && databaseVersion != null || databaseProduct != null && databaseVersion == null) {
			throw new CommandException("Set databaseProduct and databaseVersion together");
		}
		if (databaseProduct != null) {
			if (!databaseVersion.matches("\\d+(\\.\\d+)*")) {
				throw new CommandException("databaseVersion must be a number such as 17 or 8.4: " + databaseVersion);
			}
			final String[] version = databaseVersion.split("\\.");
			builder.database(databaseProduct, Integer.parseInt(version[0]),
					version.length > 1 ? Integer.parseInt(version[1]) : 0);
		}
		return builder.build();
	}

	private static DbCommonObject<?> read(final File file) {
		final DbCommonObject<?> schema;
		try {
			schema = SchemaUtils.readXml(file);
		} catch (final IOException e) {
			throw new UncheckedIOException("Schema XML cannot be read: " + file, e);
		}
		if (schema instanceof Catalog || schema instanceof Schema || schema instanceof SchemaCollection) {
			return schema;
		}
		throw new CommandException("Schema XML must hold a catalog, schemas or a schema: " + file);
	}

	/** The database that the SQL is for; generic SQL would be a guess. */
	private static Dialect dialect(final DbCommonObject<?> candidate) {
		Dialect dialect = null;
		if (candidate instanceof final Catalog catalog && catalog.getProductName() != null) {
			dialect = catalog.getDialect();
		} else if (candidate instanceof final Schema schema) {
			dialect = schema.getProductName() == null ? null : schema.getDialect();
		} else {
			for (final Schema schema : candidate instanceof final Catalog catalog ? catalog.getSchemas()
					: (SchemaCollection) candidate) {
				if (schema.getProductName() != null) {
					dialect = schema.getDialect();
					break;
				}
			}
		}
		if (dialect == null || dialect.getClass() == Dialect.class) {
			throw new CommandException("The target database is unknown: set databaseProduct and databaseVersion, or use"
					+ " a baseline that records them, with the dialect module on the class path");
		}
		return dialect;
	}

	/** A new database, in which only the default schema exists. */
	private Catalog empty(final Catalog candidate) {
		final Catalog catalog = candidate.clone();
		catalog.getSchemas().clear();
		candidate.getSchemas().stream().filter(s -> s.getName() != null && s.getName().equals(defaultSchema))
				.forEach(s -> catalog.getSchemas().add(new Schema(s.getName())));
		return catalog;
	}

	private List<SqlOperation> diff(final DbCommonObject<?> baseline, final DbCommonObject<?> candidate) {
		final GenerateDiffSqlCommand command = new GenerateDiffSqlCommand();
		command.setOut(getOut());
		command.setConsoleOutputLevel(getConsoleOutputLevel());
		command.setOriginal(baseline);
		command.setTarget(candidate);
		if (columnRenamesFile != null) {
			command.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT);
			command.setColumnRenamesFile(columnRenamesFile);
		}
		command.run();
		return command.getSqlOperations();
	}

	private static String xml(final DbCommonObject<?> object) {
		final StringWriter writer = new StringWriter();
		try {
			object.writeXml(writer);
		} catch (final XMLStreamException e) {
			throw new CommandException("The candidate schema cannot be written as XML", e);
		}
		return lines(writer);
	}

	private static String sql(final List<SqlOperation> operations) {
		final StringWriter writer = new StringWriter();
		try {
			new WriterSqlExecutor(writer).execute(operations);
		} catch (final Exception e) {
			throw new CommandException("The SQL cannot be written", e);
		}
		return lines(writer);
	}

	/** The same line ends on every platform. */
	private static String lines(final StringWriter writer) {
		return writer.toString().replace("\r\n", "\n");
	}

	private String report(final SchemaDeclaration declaration, final SchemaDeclarationResult compiled,
			final Dialect dialect, final int operations, final Map<String, String> texts) {
		final Map<String, Object> report = new LinkedHashMap<>();
		report.put("artifactType", ARTIFACT_TYPE);
		report.put("formatVersion", 1);
		final Map<String, Object> database = new LinkedHashMap<>();
		database.put("product", dialect.getProductName());
		database.put("dialect", dialect.getClass().getName());
		report.put("database", database);
		report.put("scope", completeScope ? "COMPLETE" : "PARTIAL");
		final Map<String, Object> inputs = new LinkedHashMap<>();
		inputs.put("declarationFingerprint", declaration.fingerprint());
		inputs.put("baselineSha256", sha256(baselineFile));
		inputs.put("managedScopeSha256", sha256(managedScopeFile));
		inputs.put("supplementSha256", supplementFiles.stream().map(GenerateJavaSchemaCommand::sha256).toList());
		inputs.put("dropsSha256", sha256(dropsFile));
		inputs.put("columnRenamesSha256", sha256(columnRenamesFile));
		report.put("inputs", inputs);
		final Map<String, Object> hashes = new LinkedHashMap<>();
		texts.forEach(
				(name, text) -> hashes.put(name, FingerprintBuilder.sha256(text.getBytes(StandardCharsets.UTF_8))));
		report.put("outputSha256", hashes);
		report.put("sqlOperations", operations);
		report.put("tables", compiled.tables().stream().map(table -> {
			final Map<String, Object> map = new LinkedHashMap<>();
			map.put("class", table.type().getName());
			map.put("catalog", table.catalog());
			map.put("schema", table.schema());
			map.put("name", table.name());
			map.put("columns", table.columns());
			return map;
		}).toList());
		report.put("notes", compiled.notes().stream().map(note -> {
			final Map<String, Object> map = new LinkedHashMap<>();
			map.put("code", note.code().name());
			map.put("object", note.object());
			map.put("message", note.message());
			return map;
		}).toList());
		return MAPPER.writeValueAsString(report).replace("\r\n", "\n") + "\n";
	}

	private static String sha256(final File file) {
		if (file == null) {
			return null;
		}
		try {
			return FingerprintBuilder.sha256(Files.readAllBytes(file.toPath()));
		} catch (final IOException e) {
			throw new UncheckedIOException("Cannot read " + file, e);
		}
	}

	private void write(final Map<String, File> outputs, final Map<String, String> texts) {
		try {
			Files.createDirectories(outputDirectory.toPath());
			for (final Map.Entry<String, String> text : texts.entrySet()) {
				Files.writeString(outputs.get(text.getKey()).toPath(), text.getValue(), StandardCharsets.UTF_8);
			}
		} catch (final IOException e) {
			throw new UncheckedIOException("Cannot write to " + outputDirectory, e);
		}
	}
}
