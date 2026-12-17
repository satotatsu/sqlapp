/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.model;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.sqlapp.data.db.command.migration.bulk.BulkMigrationColumnType;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;
import com.sqlapp.data.schemas.migration.MigrationModelReferences;
import com.sqlapp.data.schemas.migration.MigrationModelSource;
import com.sqlapp.data.schemas.migration.MigrationModelUnitTest;
import com.sqlapp.data.schemas.migration.MigrationTransformPlan;
import com.sqlapp.data.schemas.migration.MigrationTreeStep;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.util.YamlConverter;

/** Reads model YAML and its SQL files into a validated plan. */
public final class MigrationModelConfigurationResolver {

	private final MigrationStepClasses stepClasses;

	/** A resolver whose step classes come from sqlapp's own class path. */
	public MigrationModelConfigurationResolver() {
		this(new MigrationStepClasses(List.of()));
	}

	/**
	 * @param stepClasses loader of step work classes; the caller closes it after
	 *                    the run
	 */
	public MigrationModelConfigurationResolver(final MigrationStepClasses stepClasses) {
		this.stepClasses = java.util.Objects.requireNonNull(stepClasses, "stepClasses");
	}

	/**
	 * @param transform        the models with the tree steps
	 * @param strictReferences whether the YAML turns reads without references into
	 *                         errors
	 */
	public record Resolution(MigrationModelPlan plan, List<MigrationModelUnitTest> unitTests,
			List<MigrationModelDataTest> dataTests, boolean strictReferences, MigrationTransformPlan transform) {
		public Resolution(final MigrationModelPlan plan, final List<MigrationModelUnitTest> unitTests) {
			this(plan, unitTests, List.of());
		}

		public Resolution(final MigrationModelPlan plan, final List<MigrationModelUnitTest> unitTests,
				final List<MigrationModelDataTest> dataTests) {
			this(plan, unitTests, dataTests, false, MigrationTransformPlan.of(plan));
		}

		public Resolution {
			unitTests = List.copyOf(unitTests);
			dataTests = List.copyOf(dataTests);
			java.util.Objects.requireNonNull(transform, "transform");
		}
	}

	public Resolution resolve(final File configurationFile) {
		if (configurationFile == null || !configurationFile.isFile()) {
			throw new CommandException("Migration model configuration file is required"
					+ (configurationFile == null ? "." : ": " + configurationFile.getAbsolutePath()));
		}
		final MigrationModelConfiguration value;
		try {
			final YamlConverter converter = new YamlConverter();
			converter.setFailOnUnknownProperties(true);
			value = converter.fromJsonString(configurationFile, MigrationModelConfiguration.class);
		} catch (RuntimeException e) {
			throw new CommandException("Failed to read migration model configuration: "
					+ configurationFile.getAbsolutePath() + ": " + e.getMessage(), e);
		}
		if (value == null || value.getModels() == null || value.getModels().isEmpty()) {
			throw new CommandException("models is required in migration model configuration.");
		}
		try {
			final List<MigrationModelSource> sources = new ArrayList<>();
			for (final var source : nullToEmpty(value.getSources())) {
				sources.add(source(configurationFile, source));
			}
			final List<MigrationModel> models = new ArrayList<>();
			for (final var model : value.getModels()) {
				models.add(model(configurationFile, model));
			}
			final MigrationModelPlan plan = MigrationModelPlan.of(models, sources);
			final List<MigrationModelUnitTest> unitTests = new ArrayList<>();
			final Map<String, Boolean> ids = new LinkedHashMap<>();
			for (final var test : nullToEmpty(value.getUnitTests())) {
				final MigrationModelUnitTest unitTest = unitTest(test);
				if (unitTest.incremental() && !plan.model(unitTest.model()).isIncremental()) {
					throw new IllegalArgumentException("Unit test " + unitTest.id() + " sets incremental, but model "
							+ unitTest.model() + " is not incremental.");
				}
				if (ids.put(unitTest.id(), Boolean.TRUE) != null) {
					throw new IllegalArgumentException("Duplicate unit test name: " + unitTest.id());
				}
				unitTests.add(unitTest);
			}
			final List<MigrationModelDataTest> dataTests = new ArrayList<>();
			final Map<String, Boolean> dataTestIds = new LinkedHashMap<>();
			for (final var model : value.getModels()) {
				for (final var test : nullToEmpty(model.getDataTests())) {
					if (test != null && test.getTable() != null) {
						throw new IllegalArgumentException("Data test of model " + model.getName()
								+ " sets table, which only a step's test uses.");
					}
					final MigrationModelDataTest dataTest = dataTest(plan, plan.model(model.getName()), test, null);
					if (dataTestIds.put(dataTest.id().toLowerCase(Locale.ROOT), Boolean.TRUE) != null) {
						throw new IllegalArgumentException(
								"Duplicate data test name: " + dataTest.id() + ". Give the tests distinct names.");
					}
					dataTests.add(dataTest);
				}
			}
			final List<MigrationTreeStep> steps = new ArrayList<>();
			for (final var step : nullToEmpty(value.getSteps())) {
				final List<MigrationModelDataTest> stepTests = new ArrayList<>();
				final MigrationTreeStep declared = step(step, List.of());
				for (final var test : nullToEmpty(step.getDataTests())) {
					final MigrationModelDataTest dataTest = stepDataTest(plan, declared, test);
					if (dataTestIds.put(dataTest.id().toLowerCase(Locale.ROOT), Boolean.TRUE) != null) {
						throw new IllegalArgumentException(
								"Duplicate data test name: " + dataTest.id() + ". Give the tests distinct names.");
					}
					stepTests.add(dataTest);
				}
				dataTests.addAll(stepTests);
				steps.add(step(step, stepTests));
			}
			final MigrationTransformPlan transform = MigrationTransformPlan.of(plan, steps);
			return new Resolution(plan, unitTests, dataTests, value.isStrictReferences(), transform);
		} catch (IllegalArgumentException e) {
			throw new CommandException("Invalid migration model configuration: " + e.getMessage(), e);
		}
	}

	/**
	 * A YAML step. Its class is loaded and checked without initialization; the
	 * logic text covers the class, the step class path digest and the data tests.
	 */
	private MigrationTreeStep step(final MigrationModelConfiguration.Step value,
			final List<MigrationModelDataTest> tests) {
		if (value == null || value.getName() == null || value.getName().isBlank()) {
			throw new IllegalArgumentException("Each step needs a name.");
		}
		final String name = value.getName();
		final List<MigrationTreeStep.TableName> writes = new ArrayList<>();
		for (final String write : nullToEmpty(value.getWrites())) {
			final String[] parts = write == null ? new String[0] : write.split("\\.", -1);
			if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
				throw new IllegalArgumentException("Step " + name + " writes " + write
						+ ": name each written table as schema.table, because the tables already exist.");
			}
			writes.add(MigrationTreeStep.TableName.of(parts[0], parts[1]));
		}
		final MigrationTreeStep.Replacement replacement;
		if (value.getReplacement() == null || value.getReplacement().isBlank()) {
			replacement = null; // rejected by MigrationTreeStep with the explanation
		} else {
			try {
				replacement = MigrationTreeStep.Replacement
						.valueOf(value.getReplacement().trim().toUpperCase(Locale.ROOT));
			} catch (IllegalArgumentException e) {
				throw new IllegalArgumentException("Unsupported replacement of step " + name + ": "
						+ value.getReplacement() + ". Use replace or append.");
			}
		}
		final var type = stepClasses.load(name, value.getClassName());
		final StringBuilder logic = new StringBuilder("class=").append(type.getName());
		if (stepClasses.digest() != null) {
			logic.append("\nclasspath=").append(stepClasses.digest());
		}
		for (final MigrationModelDataTest test : tests) {
			logic.append("\ndataTest=").append(test);
		}
		return new MigrationTreeStep(name, value.getVersion(), nullToEmpty(value.getReads()), writes, replacement,
				List.of(), stepClasses.work(name, type), value.getParameters(), logic.toString());
	}

	private static MigrationModelDataTest stepDataTest(final MigrationModelPlan plan, final MigrationTreeStep step,
			final MigrationModelConfiguration.DataTest value) {
		if (value == null) {
			throw new IllegalArgumentException("Empty data test in step " + step.name() + ".");
		}
		final String table;
		if (value.getTable() == null || value.getTable().isBlank()) {
			if (step.writes().size() != 1) {
				throw new IllegalArgumentException("Each data test of step " + step.name() + " needs table: one of "
						+ step.writes() + (value.getName() == null ? "." : ": " + value.getName()));
			}
			table = step.writes().getFirst().toString();
		} else {
			table = written(step, value.getTable(), "Data test of step " + step.name() + " tests");
		}
		final MigrationModel owner = new MigrationModel(step.name(), null, "SELECT 1",
				MigrationModel.Materialization.VIEW, Map.of());
		final MigrationModelDataTest test = dataTest(plan, owner, value, step);
		// A default name names the table too, so tests of two tables do not clash.
		final String id = value.getName() != null && !value.getName().isBlank() ? test.id()
				: step.name() + "." + table + test.id().substring(step.name().length());
		return new MigrationModelDataTest(id, step.name(), test.kind(), test.columns(), test.values(),
				test.to() != null && test.to().contains(".")
						? written(step, test.to(), "Data test " + test.id() + " references")
						: test.to(),
				test.fields(), test.expression(), test.min(), test.max(), test.sql(), test.severity(), table);
	}

	/** The written table of the step that the name denotes, as schema.table. */
	private static String written(final MigrationTreeStep step, final String name, final String what) {
		return step.writes().stream().map(MigrationTreeStep.TableName::toString)
				.filter(write -> write.equalsIgnoreCase(name.trim())).findFirst()
				.orElseThrow(() -> new IllegalArgumentException(
						what + " " + name + ", which is not one of its writes " + step.writes()));
	}

	private static MigrationModel model(final File configurationFile, final MigrationModelConfiguration.Model value) {
		final boolean file = value.getSql() != null && !value.getSql().isBlank();
		final boolean inline = value.getQuery() != null && !value.getQuery().isBlank();
		if (file == inline) {
			throw new IllegalArgumentException(
					"Specify either sql (file) or query (inline SQL) for model: " + value.getName());
		}
		final String sql;
		if (file) {
			final File sqlFile = resolve(configurationFile, value.getSql());
			if (!sqlFile.isFile()) {
				throw new IllegalArgumentException(
						"SQL file of model " + value.getName() + " does not exist: " + sqlFile.getAbsolutePath());
			}
			try {
				sql = Files.readString(sqlFile.toPath(), StandardCharsets.UTF_8);
			} catch (IOException e) {
				throw new CommandException(
						"Failed to read SQL file of model " + value.getName() + ": " + sqlFile.getAbsolutePath(), e);
			}
		} else {
			sql = value.getQuery();
		}
		return new MigrationModel(value.getName(), value.getSchema(), stripStatementEnd(sql), materialization(value),
				value.getParameters(), columns(value), value.getPrimaryKey(), storage(value));
	}

	private static MigrationModel.Storage storage(MigrationModelConfiguration.Model value) {
		if (value.getStorage() == null || value.getStorage().isBlank())
			return MigrationModel.Storage.DEFAULT;
		try {
			return MigrationModel.Storage.valueOf(value.getStorage().strip().toUpperCase(java.util.Locale.ROOT));
		} catch (IllegalArgumentException invalid) {
			throw new IllegalArgumentException("Unknown storage for model " + value.getName() + ": "
					+ value.getStorage() + ". Use rowstore or columnstore, or omit storage for the engine default.",
					invalid);
		}
	}

	/**
	 * A model is embedded in CREATE ... AS, so a trailing terminator is removed.
	 */
	static String stripStatementEnd(final String sql) {
		return MigrationModelReferences.stripStatementEnd(sql);
	}

	private static List<MigrationModelColumn> columns(final MigrationModelConfiguration.Model value) {
		final List<MigrationModelColumn> columns = new ArrayList<>();
		for (final var column : value.getColumns() == null ? List.<MigrationModelConfiguration.Column>of()
				: value.getColumns()) {
			if (column == null || column.getType() == null || column.getType().isBlank()) {
				throw new IllegalArgumentException("Each declared column of model " + value.getName()
						+ " needs a name and a type, such as {name: NAME, type: VARCHAR(50)}.");
			}
			final BulkMigrationColumnType type;
			try {
				type = BulkMigrationColumnType.parse(column.getType());
			} catch (IllegalArgumentException e) {
				throw new IllegalArgumentException(
						"Column " + column.getName() + " of model " + value.getName() + ": " + e.getMessage(), e);
			}
			columns.add(new MigrationModelColumn(column.getName(), type.dataType(), type.length(), type.scale(),
					column.isNotNull()));
		}
		return columns;
	}

	private static MigrationModel.Materialization materialization(final MigrationModelConfiguration.Model value) {
		if (value.getMaterialized() == null || value.getMaterialized().isBlank()) {
			return MigrationModel.Materialization.VIEW;
		}
		try {
			return MigrationModel.Materialization.valueOf(value.getMaterialized().trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("Unsupported materialized value for model " + value.getName() + ": "
					+ value.getMaterialized() + ". Use view, table or incremental.");
		}
	}

	private static MigrationModelSource source(final File configurationFile,
			final MigrationModelConfiguration.Source value) {
		if (value.getFile() != null && !value.getFile().isBlank()) {
			if (value.getTable() != null && !value.getTable().isBlank()) {
				throw new IllegalArgumentException("Specify either table or file for source: " + value.getName());
			}
			final File file = resolve(configurationFile, value.getFile());
			final boolean glob = value.getFile().contains("*") || value.getFile().contains("?");
			if (!glob && !file.isFile()) {
				throw new IllegalArgumentException(
						"File of source " + value.getName() + " does not exist: " + file.getAbsolutePath());
			}
			return new MigrationModelSource(value.getName(), value.getSchema(), null,
					file.getAbsolutePath().replace('\\', '/'), value.getFormat(), value.getFile().replace('\\', '/'));
		}
		String schema = value.getSchema();
		String table = value.getTable();
		if (table != null && (schema == null || schema.isBlank())) {
			final String[] parts = table.split("\\.", -1);
			if (parts.length == 2) {
				schema = parts[0];
				table = parts[1];
			} else if (parts.length > 2) {
				throw new IllegalArgumentException("Source table must be table or schema.table: " + value.getTable()
						+ ". Specify schema separately when a name contains a dot.");
			}
		}
		return new MigrationModelSource(value.getName(), schema, table, null, value.getFormat());
	}

	private static MigrationModelUnitTest unitTest(final MigrationModelConfiguration.UnitTest value) {
		final Map<String, MigrationModelUnitTest.Fixture> given = new LinkedHashMap<>();
		for (final var entry : value.getGiven() == null ? Map.<String, MigrationModelConfiguration.Given>of().entrySet()
				: value.getGiven().entrySet()) {
			final var fixture = entry.getValue();
			if (fixture == null) {
				throw new IllegalArgumentException(
						"Fixture is empty for " + entry.getKey() + " in unit test: " + value.getName());
			}
			try {
				given.put(entry.getKey(),
						new MigrationModelUnitTest.Fixture(fixture.getColumns(), fixture.getRows(), fixture.getSql()));
			} catch (IllegalArgumentException e) {
				throw new IllegalArgumentException(
						"Unit test " + value.getName() + ", given " + entry.getKey() + ": " + e.getMessage());
			}
		}
		if (value.getExpect() == null || value.getExpect().getRows() == null) {
			throw new IllegalArgumentException("expect.rows is required in unit test: " + value.getName());
		}
		final List<List<String>> expected = new ArrayList<>();
		for (final List<Object> row : value.getExpect().getRows()) {
			final List<String> canonical = new ArrayList<>();
			for (final Object cell : row) {
				canonical.add(cell == null ? null : String.valueOf(cell));
			}
			expected.add(canonical);
		}
		return new MigrationModelUnitTest(value.getName(), value.getModel(), given, expected, value.isOrdered(),
				value.isIncremental());
	}

	/**
	 * @param step for a step's test, the step: relationships may reference its
	 *             written tables; otherwise null
	 */
	private static MigrationModelDataTest dataTest(final MigrationModelPlan plan, final MigrationModel model,
			final MigrationModelConfiguration.DataTest value, final MigrationTreeStep step) {
		if (value == null) {
			throw new IllegalArgumentException("Empty data test in model " + model.name() + ".");
		}
		final List<MigrationModelDataTest.Kind> kinds = new ArrayList<>();
		if (value.getNotNull() != null) {
			kinds.add(MigrationModelDataTest.Kind.NOT_NULL);
		}
		if (value.getUnique() != null) {
			kinds.add(MigrationModelDataTest.Kind.UNIQUE);
		}
		if (value.getAcceptedValues() != null) {
			kinds.add(MigrationModelDataTest.Kind.ACCEPTED_VALUES);
		}
		if (value.getRelationships() != null) {
			kinds.add(MigrationModelDataTest.Kind.RELATIONSHIPS);
		}
		if (value.getExpression() != null) {
			kinds.add(MigrationModelDataTest.Kind.EXPRESSION);
		}
		if (value.getRowCount() != null) {
			kinds.add(MigrationModelDataTest.Kind.ROW_COUNT);
		}
		if (value.getSql() != null) {
			kinds.add(MigrationModelDataTest.Kind.SQL);
		}
		if (kinds.size() != 1) {
			throw new IllegalArgumentException("Each data test of model " + model.name() + " needs exactly one of"
					+ " notNull, unique, acceptedValues, relationships, expression, rowCount and sql"
					+ (value.getName() == null ? "." : ": " + value.getName()));
		}
		final MigrationModelDataTest.Kind kind = kinds.getFirst();
		List<String> columns = List.of();
		List<Object> values = List.of();
		String to = null;
		List<String> fields = List.of();
		Long min = null;
		Long max = null;
		switch (kind) {
		case NOT_NULL -> columns = value.getNotNull();
		case UNIQUE -> columns = value.getUnique();
		case ACCEPTED_VALUES -> {
			columns = value.getAcceptedValues().getColumn() == null ? List.of()
					: List.of(value.getAcceptedValues().getColumn());
			values = value.getAcceptedValues().getValues();
		}
		case RELATIONSHIPS -> {
			final var relationships = value.getRelationships();
			columns = oneOrMany(model, "column", relationships.getColumn(), relationships.getColumns());
			fields = oneOrMany(model, "field", relationships.getField(), relationships.getFields());
			to = relationships.getTo();
			if (to != null && !(step != null && to.contains("."))
					&& plan.models().stream()
							.noneMatch(candidate -> candidate.name().equalsIgnoreCase(relationships.getTo()))
					&& plan.sources().values().stream()
							.noneMatch(candidate -> candidate.name().equalsIgnoreCase(relationships.getTo()))) {
				throw new IllegalArgumentException(
						"Data test of model " + model.name() + " references an unknown model or source: " + to);
			}
		}
		case ROW_COUNT -> {
			min = value.getRowCount().getMin();
			max = value.getRowCount().getMax();
		}
		case SQL -> plan.checkReferences(value.getSql(), "Data test of model " + model.name());
		case EXPRESSION -> {
		}
		}
		final String name = value.getName() != null && !value.getName().isBlank() ? value.getName()
				: model.name() + "." + kind.name().toLowerCase(Locale.ROOT)
						+ (columns.isEmpty() ? "" : "(" + String.join(",", columns) + ")");
		final MigrationModelDataTest.Severity severity;
		try {
			severity = value.getSeverity() == null ? MigrationModelDataTest.Severity.ERROR
					: MigrationModelDataTest.Severity.valueOf(value.getSeverity().trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(
					"Unsupported severity of data test " + name + ": " + value.getSeverity() + ". Use error or warn.");
		}
		if (model.hasDeclaredColumns()) {
			for (final String column : columns) {
				if (model.columns().stream().noneMatch(declared -> declared.name().equalsIgnoreCase(column))) {
					throw new IllegalArgumentException("Data test " + name + " uses a column that model " + model.name()
							+ " does not declare: " + column);
				}
			}
		}
		return new MigrationModelDataTest(name, model.name(), kind, columns, values, to, fields, value.getExpression(),
				min, max, value.getSql(), severity);
	}

	private static List<String> oneOrMany(final MigrationModel model, final String property, final String one,
			final List<String> many) {
		if (one != null && many != null) {
			throw new IllegalArgumentException("Set either " + property + " or " + property
					+ "s in a relationships test of model " + model.name() + ".");
		}
		return one != null ? List.of(one) : many == null ? List.of() : many;
	}

	private static File resolve(final File configurationFile, final String path) {
		final File file = new File(path);
		return file.isAbsolute() ? file : new File(configurationFile.getAbsoluteFile().getParentFile(), path);
	}

	private static <T> List<T> nullToEmpty(final List<T> values) {
		return values == null ? List.of() : values;
	}
}
