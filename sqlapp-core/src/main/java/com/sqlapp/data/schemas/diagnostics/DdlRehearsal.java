/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.metadata.SchemaReader;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.EqualsHandler;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions.RehearsalStatement;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.Cleanup;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementOutcome;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementResult;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.Status;

/**
 * Runs a migration on an isolated, disposable database: creates the schema
 * before the change, runs the migration statements one by one, reads the result
 * back and compares it with the schema after the change.
 * <p>
 * Every schema named by the two models must be empty (or missing) in the target
 * before anything runs; objects the rehearsal did not create are never dropped.
 * Product-specific SQL comes from the dialect of the connection.
 * </p>
 */
public final class DdlRehearsal {

	/** Source of statements generated from the Schema models. */
	public static final String GENERATED = "GENERATED";

	private DdlRehearsal() {
	}

	/**
	 * Rehearses the change from {@code before} to {@code after}.
	 *
	 * @param before  the schema before the change: a {@link Catalog} or a
	 *                {@link Schema}
	 * @param after   the schema after the change, of the same type
	 * @param options the target database and settings
	 * @throws DiagnosticConfigurationException when the inputs do not fit or the
	 *                                          target is not empty or not the
	 *                                          modeled product
	 * @throws DdlRehearsalException            when the connection or reading the
	 *                                          schema back fails
	 */
	public static DdlRehearsalResult run(final DbCommonObject<?> before, final DbCommonObject<?> after,
			final DdlRehearsalOptions options) {
		Objects.requireNonNull(before, "before");
		Objects.requireNonNull(after, "after");
		Objects.requireNonNull(options, "options");
		if (before.getClass() != after.getClass() || !(before instanceof Catalog || before instanceof Schema)) {
			throw new DiagnosticConfigurationException("A rehearsal needs two catalogs or two schemas, but got "
					+ before.getClass().getSimpleName() + " and " + after.getClass().getSimpleName() + ".");
		}
		final Instant startedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		final Connection connection;
		try {
			connection = options.dataSource().getConnection();
		} catch (final SQLException e) {
			throw new DdlRehearsalException("The rehearsal cannot connect: " + e.getMessage(), e);
		}
		try {
			connection.setAutoCommit(true);
			return new Run(connection, before, after, options, startedAt).execute();
		} catch (final SQLException e) {
			throw new DdlRehearsalException("The rehearsal failed: " + e.getMessage(), e);
		} finally {
			try {
				connection.close();
			} catch (final SQLException ignored) {
				// Every statement ran with auto-commit; nothing is pending.
			}
		}
	}

	private static final class Run {
		private final Connection connection;
		private DbCommonObject<?> before;
		private DbCommonObject<?> after;
		private final DdlRehearsalOptions options;
		private final Instant startedAt;
		private Dialect dialect;
		private String catalogName;
		/** Target schemas by name, in model order. */
		private final Map<String, Boolean> schemas = new LinkedHashMap<>();
		private final List<String> createdSchemas = new ArrayList<>();

		Run(final Connection connection, final DbCommonObject<?> before, final DbCommonObject<?> after,
				final DdlRehearsalOptions options, final Instant startedAt) {
			this.connection = connection;
			this.before = before;
			this.after = after;
			this.options = options;
			this.startedAt = startedAt;
		}

		DdlRehearsalResult execute() throws SQLException {
			final DdlRehearsalResult.Database database = checkTarget();
			// Generate SQL for the connected product and version; the inputs stay
			// unchanged.
			before = withDialect(before);
			after = withDialect(after);
			final SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
			final EqualsHandler equalsHandler = options.equalsHandler() != null ? options.equalsHandler()
					: new DefaultSchemaEqualsHandler();
			final List<StatementResult> setup = new ArrayList<>();
			final List<StatementResult> statements = new ArrayList<>();
			Status status = null;
			String reason = null;
			SchemaDriftResult drift = null;
			DbCommonObject<?> normalized = null;
			Cleanup cleanup = Cleanup.KEPT;
			String cleanupMessage = null;
			try {
				// CREATE_BEFORE
				final List<RehearsalStatement> createBefore = new ArrayList<>();
				for (final Map.Entry<String, Boolean> schema : schemas.entrySet()) {
					if (!schema.getValue()) {
						for (final SqlOperation operation : registry.createSql(emptySchema(schema.getKey()),
								SqlType.CREATE)) {
							createBefore.add(new RehearsalStatement("CREATE_SCHEMA", operation.getSqlText()));
						}
						createdSchemas.add(schema.getKey());
					}
				}
				createBefore.addAll(diffSql(registry, empty(before), before, equalsHandler, "CREATE_BEFORE"));
				if (!runAll(createBefore, setup)) {
					status = Status.INDETERMINATE;
					reason = "The schema before the change could not be created, so the migration was not tried: "
							+ setup.getLast().message();
				} else {
					// APPLY
					final List<RehearsalStatement> migration = options.statements() != null ? options.statements()
							: diffSql(registry, before, after, equalsHandler, GENERATED);
					if (!runAll(migration, statements)) {
						status = Status.FAILED;
						reason = "A statement failed: "
								+ statements.stream().filter(s -> s.outcome() == StatementOutcome.FAILED).findFirst()
										.orElseThrow().message();
					}
				}
				// READ_BACK (also for the cleanup)
				normalized = readBack();
				if (status == null) {
					// COMPARE
					drift = SchemaDriftAnalyzer.analyze(after, normalized, SchemaDriftOptions.defaults()
							.withUnsetExpectedMatches(true).withPolicy(options.driftPolicy()).withInputNotes(List.of(
									"Actual schema read back " + "from the rehearsal database after the migration.")));
					if (drift.policyPassed()) {
						status = Status.PASSED;
						reason = "Every statement succeeded and the database matches the schema after the change.";
					} else {
						status = Status.FAILED;
						reason = "The database after the migration does not match the schema after the change.";
					}
				}
			} finally {
				if (options.keepObjects()) {
					cleanup = Cleanup.KEPT;
				} else {
					cleanupMessage = cleanUp(registry);
					cleanup = cleanupMessage == null ? Cleanup.DROPPED : Cleanup.FAILED;
				}
			}
			final boolean policyPassed = status == Status.PASSED
					|| (status == Status.INDETERMINATE && !options.failOnIndeterminate());
			return new DdlRehearsalResult(status, reason, database, setup, statements, drift, normalized,
					createdSchemas, cleanup, cleanupMessage, policyPassed);
		}

		// ---------------------------------------------------------- CHECK_TARGET

		private DdlRehearsalResult.Database checkTarget() throws SQLException {
			final DatabaseMetaData metaData = connection.getMetaData();
			final String productName = metaData.getDatabaseProductName() == null ? ""
					: metaData.getDatabaseProductName().strip();
			final List<String> warnings = new ArrayList<>();
			final String modeled = productName(before);
			if (modeled == null) {
				warnings.add("The Schema model records no product; the rehearsal used " + productName + ".");
			} else if (!modeled.equalsIgnoreCase(productName)) {
				throw new DiagnosticConfigurationException(
						"The rehearsal database is " + productName + ", but the Schema model is for " + modeled
								+ ". Rehearse on the product that the change " + "will be applied to.");
			}
			final Integer major = majorVersion(before);
			if (major != null && major != metaData.getDatabaseMajorVersion()) {
				warnings.add("The rehearsal database version " + metaData.getDatabaseMajorVersion() + "."
						+ metaData.getDatabaseMinorVersion() + " differs from the modeled major version " + major
						+ ".");
			}
			dialect = DialectResolver.getInstance().getDialect(connection);
			catalogName = before instanceof Catalog catalog && catalog.getName() != null ? catalog.getName()
					: connection.getCatalog();
			for (final DbCommonObject<?> model : List.of(before, after)) {
				for (final Schema schema : schemasOf(model)) {
					final String name = schema.getName() != null ? schema.getName() : connection.getSchema();
					if (name == null) {
						throw new DiagnosticConfigurationException(
								"The schema has no name and the connection has no current schema.");
					}
					schemas.putIfAbsent(name, Boolean.FALSE);
				}
			}
			final List<String> found = new ArrayList<>();
			for (final Map.Entry<String, Boolean> entry : schemas.entrySet()) {
				final Schema existing = read(entry.getKey());
				if (existing != null) {
					entry.setValue(Boolean.TRUE);
					found.addAll(objectsOf(existing));
				}
			}
			if (!found.isEmpty()) {
				throw new DiagnosticConfigurationException("The rehearsal database is not empty; sqlapp drops only "
						+ "objects that it created. Use an empty, disposable database. Found: "
						+ String.join(", ", found));
			}
			return new DdlRehearsalResult.Database(productName, metaData.getDatabaseProductVersion(),
					startedAt.toString(), warnings);
		}

		// ---------------------------------------------------------- statements

		private List<RehearsalStatement> diffSql(final SqlFactoryRegistry registry, final DbCommonObject<?> from,
				final DbCommonObject<?> to, final EqualsHandler equalsHandler, final String source) {
			final DbObjectDifference difference = diff(from, to, equalsHandler);
			final List<RehearsalStatement> result = new ArrayList<>();
			if (difference == null) {
				return result;
			}
			final SqlFactory<?> factory = registry.getSqlFactory(difference);
			if (factory == null) {
				throw new DiagnosticConfigurationException(
						"The dialect " + dialect.getProductName() + " cannot generate the diff SQL.");
			}
			for (final SqlOperation operation : factory.createDiffSql(difference)) {
				if (operation.getSqlText() != null && !operation.getSqlText().isBlank()) {
					result.add(new RehearsalStatement(source, operation.getSqlText()));
				}
			}
			return result;
		}

		@SuppressWarnings({ "unchecked", "rawtypes" })
		private static DbObjectDifference diff(final DbCommonObject<?> from, final DbCommonObject<?> to,
				final EqualsHandler equalsHandler) {
			final DbObjectDifference difference = ((com.sqlapp.data.schemas.DbObject) from)
					.diff((com.sqlapp.data.schemas.DbObject) to, equalsHandler);
			return difference;
		}

		/** Runs the statements until one fails; the rest are NOT_RUN. */
		private boolean runAll(final List<RehearsalStatement> list, final List<StatementResult> results) {
			boolean ok = true;
			int index = 1;
			for (final RehearsalStatement statement : list) {
				if (!ok) {
					results.add(new StatementResult(index++, statement.source(), statement.sql(),
							StatementOutcome.NOT_RUN, null, null, null));
					continue;
				}
				final long start = System.nanoTime();
				try (Statement jdbc = connection.createStatement()) {
					if (options.statementTimeoutSeconds() != null) {
						jdbc.setQueryTimeout(options.statementTimeoutSeconds());
					}
					jdbc.execute(statement.sql());
					results.add(new StatementResult(index++, statement.source(), statement.sql(),
							StatementOutcome.SUCCEEDED, null, null, elapsed(start)));
				} catch (final SQLException e) {
					ok = false;
					results.add(new StatementResult(index++, statement.source(), statement.sql(),
							StatementOutcome.FAILED, e.getSQLState(), e.getMessage(), elapsed(start)));
				}
			}
			return ok;
		}

		private static long elapsed(final long start) {
			return (System.nanoTime() - start) / 1_000_000L;
		}

		// ---------------------------------------------------------- READ_BACK

		private DbCommonObject<?> readBack() {
			try {
				if (after instanceof Schema schema) {
					final String name = schema.getName() != null ? schema.getName() : connection.getSchema();
					final Schema read = read(name);
					return read != null ? read : product(new Schema(name));
				}
				final Catalog catalog = product(new Catalog(((Catalog) after).getName()));
				for (final String name : schemas.keySet()) {
					final Schema read = read(name);
					if (read != null) {
						catalog.getSchemas().add(read);
					}
				}
				return catalog;
			} catch (final SQLException e) {
				throw new DdlRehearsalException("The rehearsal database could not be read back: " + e.getMessage(), e);
			}
		}

		private Schema read(final String schemaName) throws SQLException {
			final SchemaReader reader = dialect.getCatalogReader().getSchemaReader();
			reader.setCatalogName(catalogName);
			reader.setSchemaName(schemaName);
			final List<Schema> list = reader.getAllFull(connection);
			return list.isEmpty() ? null : product(list.getFirst());
		}

		private <T extends DbCommonObject<?>> T product(final T object) throws SQLException {
			final DatabaseMetaData metaData = connection.getMetaData();
			if (object instanceof Catalog catalog) {
				catalog.setProductName(metaData.getDatabaseProductName());
				catalog.setProductMajorVersion(metaData.getDatabaseMajorVersion());
				catalog.setProductMinorVersion(metaData.getDatabaseMinorVersion());
			} else if (object instanceof Schema schema && schema.getProductName() == null) {
				schema.setProductName(metaData.getDatabaseProductName());
				schema.setProductMajorVersion(metaData.getDatabaseMajorVersion());
				schema.setProductMinorVersion(metaData.getDatabaseMinorVersion());
			}
			return object;
		}

		// ---------------------------------------------------------- CLEANUP

		/**
		 * Drops what the rehearsal created; returns the failure, or {@code null}.
		 * Objects are dropped in passes until none is left, so that dependent objects
		 * (views, foreign keys) do not need an order of their own.
		 */
		private String cleanUp(final SqlFactoryRegistry registry) {
			try {
				for (final String name : schemas.keySet()) {
					String lastFailure = null;
					while (true) {
						final Schema read = read(name);
						final List<Object> objects = read == null ? List.of() : droppable(read);
						if (objects.isEmpty()) {
							break;
						}
						int dropped = 0;
						for (final Object object : objects) {
							final List<RehearsalStatement> drops = new ArrayList<>();
							for (final SqlOperation operation : registry.createSql(object, SqlType.DROP)) {
								drops.add(new RehearsalStatement("CLEANUP", operation.getSqlText()));
							}
							final List<StatementResult> results = new ArrayList<>();
							if (!drops.isEmpty() && runAll(drops, results)) {
								dropped++;
							} else {
								lastFailure = drops.isEmpty() ? "No DROP statement for " + object : failure(results);
							}
						}
						if (dropped == 0) {
							return "Objects remain in schema " + name + ": " + String.join(", ", objectsOf(read))
									+ (lastFailure != null ? ". Last failure: " + lastFailure : "");
						}
					}
				}
				final List<StatementResult> results = new ArrayList<>();
				for (final String name : createdSchemas.reversed()) {
					final List<RehearsalStatement> drops = new ArrayList<>();
					for (final SqlOperation operation : registry.createSql(emptySchema(name), SqlType.DROP)) {
						drops.add(new RehearsalStatement("CLEANUP", operation.getSqlText()));
					}
					if (!runAll(drops, results)) {
						return failure(results);
					}
				}
				return null;
			} catch (final SQLException | RuntimeException e) {
				return e.getMessage();
			}
		}

		/** Objects to drop, dependents first where the type makes it clear. */
		private static List<Object> droppable(final Schema schema) {
			final List<Object> result = new ArrayList<>();
			result.addAll(schema.getTriggers());
			result.addAll(schema.getViews());
			result.addAll(schema.getMviews());
			result.addAll(schema.getTables());
			result.addAll(schema.getSequences());
			result.addAll(schema.getSynonyms());
			result.addAll(schema.getFunctions());
			result.addAll(schema.getProcedures());
			result.addAll(schema.getPackages());
			result.addAll(schema.getTypes());
			result.addAll(schema.getDomains());
			return result;
		}

		private static String failure(final List<StatementResult> results) {
			final StatementResult failed = results.stream().filter(r -> r.outcome() == StatementOutcome.FAILED)
					.findFirst().orElseThrow();
			return failed.message() + " SQL: " + failed.sql();
		}

		// ---------------------------------------------------------- models

		private DbCommonObject<?> withDialect(final DbCommonObject<?> model) {
			if (model instanceof Catalog catalog) {
				return catalog.clone().setDialect(dialect);
			}
			return ((Schema) model).clone().setDialect(dialect);
		}

		private Schema emptySchema(final String name) {
			final Schema schema = new Schema(name);
			if (catalogName != null) {
				final Catalog catalog = new Catalog(catalogName);
				catalog.getSchemas().add(schema);
			}
			return schema;
		}

		private static DbCommonObject<?> empty(final DbCommonObject<?> model) {
			if (model instanceof Schema schema) {
				final Schema empty = new Schema(schema.getName());
				empty.setProductName(schema.getProductName());
				empty.setProductMajorVersion(schema.getProductMajorVersion());
				empty.setProductMinorVersion(schema.getProductMinorVersion());
				return empty;
			}
			final Catalog catalog = (Catalog) model;
			final Catalog empty = new Catalog(catalog.getName());
			empty.setProductName(catalog.getProductName());
			empty.setProductMajorVersion(catalog.getProductMajorVersion());
			empty.setProductMinorVersion(catalog.getProductMinorVersion());
			for (final Schema schema : catalog.getSchemas()) {
				empty.getSchemas().add(new Schema(schema.getName()));
			}
			return empty;
		}

		private static List<Schema> schemasOf(final DbCommonObject<?> model) {
			if (model instanceof Schema schema) {
				return List.of(schema);
			}
			return new ArrayList<>(((Catalog) model).getSchemas());
		}

		private static String productName(final DbCommonObject<?> model) {
			if (model instanceof Catalog catalog) {
				return catalog.getProductName();
			}
			return ((Schema) model).getProductName();
		}

		private static Integer majorVersion(final DbCommonObject<?> model) {
			if (model instanceof Catalog catalog) {
				return catalog.getProductMajorVersion();
			}
			return ((Schema) model).getProductMajorVersion();
		}

		/** Objects that make a schema non-empty, as "TYPE name". */
		private static List<String> objectsOf(final Schema schema) {
			final List<String> result = new ArrayList<>();
			schema.getTables().forEach(o -> result.add("TABLE " + schema.getName() + "." + o.getName()));
			schema.getViews().forEach(o -> result.add("VIEW " + schema.getName() + "." + o.getName()));
			schema.getMviews().forEach(o -> result.add("MATERIALIZED VIEW " + schema.getName() + "." + o.getName()));
			schema.getSequences().forEach(o -> result.add("SEQUENCE " + schema.getName() + "." + o.getName()));
			schema.getFunctions().forEach(o -> result.add("FUNCTION " + schema.getName() + "." + o.getName()));
			schema.getProcedures().forEach(o -> result.add("PROCEDURE " + schema.getName() + "." + o.getName()));
			schema.getPackages().forEach(o -> result.add("PACKAGE " + schema.getName() + "." + o.getName()));
			schema.getTriggers().forEach(o -> result.add("TRIGGER " + schema.getName() + "." + o.getName()));
			schema.getTypes().forEach(o -> result.add("TYPE " + schema.getName() + "." + o.getName()));
			schema.getDomains().forEach(o -> result.add("DOMAIN " + schema.getName() + "." + o.getName()));
			schema.getSynonyms().forEach(o -> result.add("SYNONYM " + schema.getName() + "." + o.getName()));
			return result;
		}
	}
}
