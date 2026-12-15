/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import com.sqlapp.data.db.command.migration.verification.MigrationTransformationTestResult;
import com.sqlapp.data.db.command.migration.verification.MigrationTransformationTestRunner;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;
import com.sqlapp.data.schemas.migration.MigrationModelReferences;
import com.sqlapp.data.schemas.migration.MigrationModelReferences.Kind;
import com.sqlapp.data.schemas.migration.MigrationModelUnitTest;
import com.sqlapp.data.schemas.migration.MigrationTransformationTest;
import com.sqlapp.data.schemas.migration.MigrationTransformPlan;
import com.sqlapp.data.schemas.migration.MigrationTreeStep;
import com.sqlapp.jdbc.sql.JdbcTreeDataSession;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelTransactionEvidence;

/**
 * Builds models in dependency order inside the connected engine, checks them
 * with data tests and runs model unit tests against inline fixtures.
 */
public final class MigrationModelRunner {

	private MigrationModelRunner() {
	}

	public enum Status {
		/**
		 * Built and published; post-build data test results are reported separately.
		 */
		SUCCESS, FAILED,
		/** Not built because an earlier model failed. */
		SKIPPED,
		/** Built, then rolled back because a later model or a data test failed. */
		ROLLED_BACK
	}

	/**
	 * @param materialization the model's materialization, or null for a tree step
	 * @param tree            the tree execution evidence of a step (operations,
	 *                        root batches and counts, no row values), or null. It
	 *                        is kept when the run rolls back. The session never
	 *                        owns the run transaction, so its outcome is
	 *                        {@code PENDING}; {@link #status()} and {@link Result}
	 *                        say whether the run committed.
	 */
	public record ModelResult(String name, MigrationModel.Materialization materialization, Status status,
			long elapsedMillis, String message, com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult tree) {
		public ModelResult(String name, MigrationModel.Materialization materialization, Status status,
				long elapsedMillis, String message) {
			this(name, materialization, status, elapsedMillis, message, null);
		}

		/** Whether this is the result of a tree step. */
		public boolean isTreeStep() {
			return materialization == null;
		}
	}

	/**
	 * @param models        models in build order
	 * @param dataTests     data test results, or null when the build failed or no
	 *                      tests were given
	 * @param committed     whether the complete run succeeded, including its data
	 *                      tests
	 * @param transactional whether failure rolls every model of the run back
	 * @param runId         ID of the run
	 * @param attemptId     ID of the transaction attempt of the run
	 * @param evidence      transaction details captured before the commit, or null
	 *                      when the engine records none
	 */
	public record Result(List<ModelResult> models, MigrationModelDataTests.Results dataTests, boolean committed,
			boolean transactional, String runId, String attemptId, MigrationModelTransactionEvidence evidence) {
		public Result(List<ModelResult> models, MigrationModelDataTests.Results dataTests, boolean committed) {
			this(models, dataTests, committed, true, null, null, null);
		}

		public Result {
			models = List.copyOf(models);
		}

		public boolean isSuccess() {
			return committed;
		}

		/**
		 * Confirmed completed publications. False does not rule out an uncertain failed
		 * DDL.
		 */
		public boolean hasPublishedModels() {
			return !transactional && models.stream().anyMatch(model -> model.status() == Status.SUCCESS);
		}

		public List<ModelResult> failures() {
			return models.stream().filter(model -> model.status() == Status.FAILED).toList();
		}
	}

	/**
	 * A commit about to be sent; see {@link Options#beforeCommit()}. It is sent
	 * only after every model was built and every ERROR data test passed.
	 *
	 * @param models    results of the built models
	 * @param dataTests data test results, or null when no tests were given
	 */
	public record CommitAttempt(String runId, String attemptId, MigrationModelTransactionEvidence evidence,
			List<ModelResult> models, MigrationModelDataTests.Results dataTests) {
		public CommitAttempt {
			models = models == null ? List.of() : List.copyOf(models);
		}
	}

	/**
	 * @param fullRefresh  rebuild incremental models from all rows
	 * @param dataTests    data tests to run before committing
	 * @param settings     replacement mode and lock timeout; engines that cannot
	 *                     honour a non-default value reject it before any change
	 * @param beforeCommit called with the run and transaction IDs just before the
	 *                     commit is sent, so that they are recorded even when the
	 *                     process ends before the commit is acknowledged; may be
	 *                     null
	 */
	public record Options(boolean fullRefresh, List<MigrationModelDataTest> dataTests,
			MigrationModelExecutionSettings settings, Consumer<CommitAttempt> beforeCommit) {
		public static final Options DEFAULT = new Options(false, List.of());

		public Options(final boolean fullRefresh, final List<MigrationModelDataTest> dataTests) {
			this(fullRefresh, dataTests, MigrationModelExecutionSettings.DEFAULT, null);
		}

		public Options {
			dataTests = dataTests == null ? List.of() : List.copyOf(dataTests);
			settings = settings == null ? MigrationModelExecutionSettings.DEFAULT : settings;
		}
	}

	/** Builds every model of the plan. */
	public static Result run(final Connection connection, final MigrationModelPlan plan) throws SQLException {
		return run(connection, plan, plan.models(), Options.DEFAULT);
	}

	public static Result run(final Connection connection, final MigrationModelPlan plan,
			final List<MigrationModel> selected) throws SQLException {
		return run(connection, plan, selected, Options.DEFAULT);
	}

	/**
	 * Builds the selected models in dependency order and then runs every given data
	 * test on the same connection, so a test sees every model of the run, including
	 * models built after the tested one. The transaction is committed only when
	 * every model was built and no ERROR test failed; otherwise every model of the
	 * run, including incremental rows and their recorded fingerprints, is rolled
	 * back. Executors without transaction support publish each model independently:
	 * earlier successes remain, data-test failure does not undo them, and no JDBC
	 * transaction methods are called. The first failed model stops the build. The
	 * connection must be in auto-commit mode: the run owns its transaction and
	 * never commits work the caller left open.
	 */
	public static Result run(final Connection connection, final MigrationModelPlan plan,
			final List<MigrationModel> selected, final Options options) throws SQLException {
		Objects.requireNonNull(plan, "plan");
		return run(connection, MigrationTransformPlan.of(plan),
				selected.stream().<MigrationTransformPlan.Node>map(MigrationTransformPlan.ModelNode::new).toList(),
				options);
	}

	/** Builds every model and tree step of the plan. */
	public static Result run(final Connection connection, final MigrationTransformPlan plan, final Options options)
			throws SQLException {
		return run(connection, plan, plan.nodes(), options);
	}

	/**
	 * Builds the selected models and tree steps in dependency order inside one
	 * transaction, as {@link #run(Connection, MigrationModelPlan, List, Options)}
	 * does for models. A tree step runs its {@link JdbcTreeDataSession} on the run
	 * transaction ({@link JdbcTreeDataSession#executeInTransaction}); its rows
	 * commit or roll back with the models. Tree steps need an engine with
	 * transactions that supports them; others reject the run before any change.
	 */
	public static Result run(final Connection connection, final MigrationTransformPlan transform,
			final List<MigrationTransformPlan.Node> nodes, final Options options) throws SQLException {
		Objects.requireNonNull(transform, "plan");
		Objects.requireNonNull(options, "options");
		final MigrationModelPlan plan = transform.models();
		final List<MigrationModel> selected = nodes.stream().filter(MigrationTransformPlan.ModelNode.class::isInstance)
				.map(node -> ((MigrationTransformPlan.ModelNode) node).model()).toList();
		final List<MigrationTreeStep> steps = nodes.stream().filter(MigrationTransformPlan.StepNode.class::isInstance)
				.map(node -> ((MigrationTransformPlan.StepNode) node).step()).toList();
		final MigrationModelExecutor executor = MigrationModelExecutorResolver.resolve(connection);
		final boolean autoCommit = connection.getAutoCommit();
		final boolean transactional = executor.supportsTransactions();
		if (!autoCommit) {
			throw new IllegalArgumentException(transactional
					? "Model runs need an auto-commit connection: the run commits its own transaction and does not join"
							+ " a transaction the caller has open. Commit or roll back that transaction and enable"
							+ " auto-commit first."
					: "This model executor requires auto-commit; model publications cannot be rolled back.");
		}
		if (!steps.isEmpty() && !transactional) {
			throw new IllegalArgumentException(
					"Tree steps run inside the model transaction; this engine publishes each model on its own.");
		}
		final String runId = UUID.randomUUID().toString();
		final String attemptId = UUID.randomUUID().toString();
		executor.reviewModels(connection, selected, options.settings());
		if (!transactional) {
			executor.beginRun(connection, selected, options.settings());
			for (var model : selected) {
				resolveSql(plan, executor, model);
				if (model.isIncremental())
					incrementalBuild(connection, plan, executor, model, options.fullRefresh());
			}
		}
		final List<ModelResult> results = new ArrayList<>();
		MigrationModelDataTests.Results dataTests = null;
		MigrationModelTransactionEvidence evidence = null;
		boolean committed = false;
		// A transaction that is not known to have ended must not be touched again:
		// restoring auto-commit would commit it.
		boolean ended = !transactional;
		Result result = null;
		Throwable thrown = null;
		if (transactional)
			connection.setAutoCommit(false);
		try {
			if (transactional) {
				executor.beginRun(connection, selected, steps, options.settings());
				evidence = executor.transactionEvidence(connection);
			}
			String failed = null;
			for (final MigrationTransformPlan.Node node : nodes) {
				final MigrationModel.Materialization kind = node instanceof MigrationTransformPlan.ModelNode m
						? m.model().materialization()
						: null;
				if (failed != null) {
					results.add(new ModelResult(node.name(), kind, Status.SKIPPED, 0,
							"Not built: " + failed + (transactional ? " failed and the run is rolled back."
									: " failed; earlier publications remain.")));
					continue;
				}
				final long started = System.nanoTime();
				if (node instanceof MigrationTransformPlan.StepNode stepNode) {
					try {
						final var tree = buildStep(connection, plan, executor, stepNode.step());
						results.add(
								new ModelResult(node.name(), null, Status.SUCCESS, elapsedMillis(started),
										"tree step " + stepNode.step().replacement() + ": " + tree.operations().size()
												+ " operations, " + tree.completedRootBatches() + " root batches",
										tree));
					} catch (SQLException | RuntimeException failure) {
						failed = "step " + node.name();
						results.add(new ModelResult(node.name(), null, Status.FAILED, elapsedMillis(started),
								com.sqlapp.jdbc.bulk.MigrationModelFailures.describe(failure, executor),
								com.sqlapp.jdbc.sql.JdbcTreeDataExecutionFailure.result(failure).orElse(null)));
					}
					continue;
				}
				final MigrationModel model = ((MigrationTransformPlan.ModelNode) node).model();
				try {
					final String built = build(connection, plan, executor, model, options.fullRefresh());
					final String rebuilt = executor.buildNote(model);
					final String note = rebuilt == null ? built : built == null ? rebuilt : built + "; " + rebuilt;
					results.add(new ModelResult(model.name(), model.materialization(), Status.SUCCESS,
							elapsedMillis(started), note));
				} catch (SQLException | RuntimeException failure) {
					failed = "model " + model.name();
					results.add(new ModelResult(model.name(), model.materialization(), Status.FAILED,
							elapsedMillis(started),
							com.sqlapp.jdbc.bulk.MigrationModelFailures.describe(failure, executor)));
				}
			}
			if (failed == null && !options.dataTests().isEmpty()) {
				dataTests = MigrationModelDataTests.run(connection, plan, plan.models(), transform.steps(),
						options.dataTests());
			}
			final String reason = failed != null ? failed + " failed"
					: dataTests != null && !dataTests.isSuccess() ? "data tests failed" : null;
			if (reason == null) {
				if (transactional) {
					if (options.beforeCommit() != null)
						options.beforeCommit()
								.accept(new CommitAttempt(runId, attemptId, evidence, results, dataTests));
					try {
						connection.commit();
					} catch (SQLException | RuntimeException failure) {
						rollbackQuietly(connection, failure);
						throw new MigrationModelTransactionException(
								MigrationModelTransactionException.Outcome.COMMIT_UNCERTAIN, runId, attemptId, evidence,
								redacted(failure, executor));
					}
					ended = true;
				}
				committed = true;
			} else if (transactional) {
				rollback(connection, runId, attemptId, evidence, null, executor);
				ended = true;
				for (int i = 0; i < results.size(); i++) {
					final ModelResult built = results.get(i);
					if (built.status() == Status.SUCCESS) {
						// A step keeps its tree evidence: what ran before the rollback.
						results.set(i, new ModelResult(built.name(), built.materialization(), Status.ROLLED_BACK,
								built.elapsedMillis(), "Rolled back: " + reason + ".", built.tree()));
					}
				}
			}
			result = new Result(results, dataTests, committed, transactional, runId, attemptId, evidence);
		} catch (MigrationModelTransactionException e) {
			thrown = e;
			throw e;
		} catch (SQLException | RuntimeException e) {
			thrown = e;
			if (transactional && !ended) {
				rollback(connection, runId, attemptId, evidence, e, executor);
				ended = true;
			}
			// Driver messages can quote row values; sqlapp's own checks cannot.
			if (e instanceof SQLException sql) {
				thrown = redacted(sql, executor);
				throw (SQLException) thrown;
			}
			throw e;
		} finally {
			if (transactional && ended) {
				try {
					executor.endRun(connection);
					connection.setAutoCommit(autoCommit);
				} catch (SQLException | RuntimeException restore) {
					if (thrown != null) {
						thrown.addSuppressed(redacted(restore, executor));
					} else {
						// The run has ended as the result shows; keep the result.
						throw new MigrationModelTransactionException(
								MigrationModelTransactionException.Outcome.CONNECTION_RESTORE_FAILED, runId, attemptId,
								evidence, redacted(restore, executor), result);
					}
				}
			}
		}
		return result;
	}

	/**
	 * Read-only review of a run of the selected models with these settings: one
	 * line per structural rebuild known from the catalog, with the views it
	 * recreates and the objects it loses. Fails like the run would when an output
	 * cannot be used.
	 */
	public static List<String> review(final Connection connection, final List<MigrationModel> selected,
			final MigrationModelExecutionSettings settings) throws SQLException {
		return MigrationModelExecutorResolver.resolve(connection).reviewModels(connection, selected,
				settings == null ? MigrationModelExecutionSettings.DEFAULT : settings);
	}

	/**
	 * A copy of a failure that keeps its type category, SQLSTATE, error code and
	 * stack trace but not the driver message or cause chain, which can quote row
	 * values. Suppressed failures are copied the same way.
	 */
	static SQLException redacted(final Throwable failure, final MigrationModelExecutor executor) {
		final Exception exception = failure instanceof Exception e ? e
				: new RuntimeException(failure.getClass().getName());
		final SQLException sql = failure instanceof SQLException e ? e : null;
		final SQLException copy = new SQLException(
				com.sqlapp.jdbc.bulk.MigrationModelFailures.describe(exception, executor),
				sql == null ? null : sql.getSQLState(), sql == null ? 0 : sql.getErrorCode());
		copy.setStackTrace(failure.getStackTrace());
		for (final Throwable suppressed : failure.getSuppressed()) {
			copy.addSuppressed(redacted(suppressed, executor));
		}
		return copy;
	}

	/**
	 * Rolls the run back. A rollback that is not acknowledged leaves the outcome
	 * unknown.
	 *
	 * @param failure the failure that ended the run, or null
	 */
	private static void rollback(final Connection connection, final String runId, final String attemptId,
			final MigrationModelTransactionEvidence evidence, final Exception failure,
			final MigrationModelExecutor executor) throws MigrationModelTransactionException {
		try {
			connection.rollback();
		} catch (SQLException | RuntimeException rollback) {
			final Throwable cause = failure == null ? rollback : failure;
			if (failure != null)
				failure.addSuppressed(rollback);
			throw new MigrationModelTransactionException(
					MigrationModelTransactionException.Outcome.ROLLBACK_UNCONFIRMED, runId, attemptId, evidence,
					redacted(cause, executor));
		}
	}

	/** Ends the session's transaction after a lost commit; proves nothing. */
	private static void rollbackQuietly(final Connection connection, final Exception failure) {
		try {
			connection.rollback();
		} catch (SQLException | RuntimeException rollback) {
			failure.addSuppressed(rollback);
		}
	}

	/**
	 * Runs a tree step on the run transaction: the session is built from the step's
	 * tables and runs in borrowed mode, so it never commits.
	 */
	private static com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult buildStep(final Connection connection,
			final MigrationModelPlan plan, final MigrationModelExecutor executor, final MigrationTreeStep step)
			throws SQLException {
		final var dialect = com.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect(connection);
		// Without declared tables, read the written ones now: beginRun holds the locks.
		final List<com.sqlapp.data.schemas.Table> tables = step.tables().isEmpty() ? readTables(connection, step)
				: step.tables();
		for (final var table : tables) {
			if (table.getDialect() == null) {
				table.setDialect(dialect);
			}
		}
		final MigrationTreeStep.Context context = new MigrationTreeStep.Context() {
			@Override
			public String relation(final String name) {
				final String read = step.reads().stream().filter(r -> r.equalsIgnoreCase(name)).findFirst()
						.orElseThrow(() -> new IllegalArgumentException(
								"Step " + step.name() + " reads " + name + " without declaring it in reads"));
				return plan.models().stream().anyMatch(m -> m.name().equalsIgnoreCase(read))
						? executor.relation(plan.model(read))
						: executor.sourceRelation(plan.source(read));
			}

			@Override
			public Connection connection() {
				return connection;
			}

			@Override
			public com.sqlapp.data.schemas.Table table(final String name) {
				final List<com.sqlapp.data.schemas.Table> matches = new ArrayList<>();
				for (int i = 0; i < step.writes().size(); i++) {
					final var write = step.writes().get(i);
					final boolean same = name.contains(".") ? write.toString().equalsIgnoreCase(name)
							: write.tableName().equalsIgnoreCase(name);
					if (same) {
						matches.add(tableOf(tables, write));
					}
				}
				if (matches.size() != 1) {
					throw new IllegalArgumentException(
							"Step " + step.name() + (matches.isEmpty() ? " does not declare " + name + " in writes"
									: " writes more than one table named " + name + "; qualify it with the schema"));
				}
				return matches.getFirst();
			}

			@Override
			public Map<String, Object> parameters() {
				return step.parameters();
			}
		};
		return executor.buildTreeStep(connection, step, () -> {
			try (var session = new JdbcTreeDataSession(connection, tables)) {
				return session.executeInTransaction(active -> step.work().run(active, context));
			}
		});
	}

	/** Reads the written tables of a step from the engine, grouped by schema. */
	private static List<com.sqlapp.data.schemas.Table> readTables(final Connection connection,
			final MigrationTreeStep step) throws SQLException {
		final Map<String, List<String>> bySchema = new LinkedHashMap<>();
		final String current = connection.getSchema();
		for (final var write : step.writes()) {
			bySchema.computeIfAbsent(write.schemaName() == null ? current : write.schemaName(), k -> new ArrayList<>())
					.add(write.tableName());
		}
		final List<com.sqlapp.data.schemas.Table> tables = new ArrayList<>();
		for (final var entry : bySchema.entrySet()) {
			final var schema = com.sqlapp.data.schemas.SchemaUtils
					.getSchema(connection, entry.getKey(), entry.getValue().toArray(String[]::new)).orElse(null);
			for (final String name : entry.getValue()) {
				final var table = schema == null ? null : schema.getTables().get(name);
				if (table == null) {
					throw new IllegalArgumentException("Step " + step.name() + " writes " + entry.getKey() + "." + name
							+ ", which does not exist");
				}
				tables.add(table);
			}
		}
		return tables;
	}

	private static com.sqlapp.data.schemas.Table tableOf(final List<com.sqlapp.data.schemas.Table> tables,
			final MigrationTreeStep.TableName write) {
		return tables.stream()
				.filter(table -> table.getName().equalsIgnoreCase(write.tableName()) && (write.schemaName() == null
						|| table.getSchemaName() == null || table.getSchemaName().equalsIgnoreCase(write.schemaName())))
				.findFirst().orElseThrow(() -> new IllegalArgumentException(
						"The step's tables do not contain the written table " + write));
	}

	/** Builds one model; returns a note for an incremental model. */
	private static String build(final Connection connection, final MigrationModelPlan plan,
			final MigrationModelExecutor executor, final MigrationModel model, final boolean fullRefresh)
			throws SQLException {
		final String sql = resolveSql(plan, executor, model);
		if (!model.isIncremental()) {
			executor.materialize(connection, model, sql);
			return null;
		}
		IncrementalBuild incremental = incrementalBuild(connection, plan, executor, model, fullRefresh);
		executor.materializeIncremental(connection, model, sql, incremental.incremental(), incremental.fingerprint());
		return incremental.note();
	}

	private record IncrementalBuild(boolean incremental, String fingerprint, String note) {
	}

	private static IncrementalBuild incrementalBuild(Connection connection, MigrationModelPlan plan,
			MigrationModelExecutor executor, MigrationModel model, boolean fullRefresh) throws SQLException {
		final String fingerprint = plan.lineageFingerprint(model.name());
		final MigrationModelExecutor.IncrementalState state = executor.incrementalState(connection, model);
		final boolean incremental;
		final String note;
		if (!state.exists()) {
			incremental = false;
			note = "built from all rows (no table yet)";
		} else if (fullRefresh) {
			incremental = false;
			note = "rebuilt from all rows (fullRefresh)";
		} else if (state.fingerprint() == null) {
			throw new IllegalStateException("The table of incremental model " + model.name()
					+ " has no lineage fingerprint, so its rows cannot be shown to come from the current definitions."
					+ " Run with fullRefresh to rebuild it from all rows.");
		} else if (!state.fingerprint().equals(fingerprint)) {
			throw new IllegalStateException("The definition of incremental model " + model.name()
					+ " or of a model or source it reads changed since its table was built."
					+ " Its rows would mix old and new definitions. Run with fullRefresh to rebuild it from all rows.");
		} else {
			incremental = true;
			note = "merged new rows";
		}
		return new IncrementalBuild(incremental, fingerprint, note);
	}

	/** Model SQL with every reference replaced by its engine relation. */
	public static String resolveSql(final MigrationModelPlan plan, final MigrationModelExecutor executor,
			final MigrationModel model) {
		return MigrationModelReferences.resolve(model.sql(),
				reference -> reference.kind() == Kind.REF ? executor.relation(plan.model(plan.target(reference)))
						: executor.sourceRelation(plan.source(plan.target(reference))));
	}

	/**
	 * Runs unit tests without creating or reading any model relation. Every model
	 * and source referenced by the tested model must have a fixture.
	 */
	public static List<MigrationTransformationTestResult> test(final Connection connection,
			final MigrationModelPlan plan, final List<MigrationModelUnitTest> unitTests) throws SQLException {
		Objects.requireNonNull(plan, "plan");
		if (unitTests.isEmpty()) {
			return List.of();
		}
		final MigrationModelExecutor executor = MigrationModelExecutorResolver.resolve(connection);
		final List<MigrationTransformationTest> tests = new ArrayList<>();
		for (final MigrationModelUnitTest unitTest : unitTests) {
			final MigrationModel model = plan.model(unitTest.model());
			final java.util.Map<String, String> fixtures = new java.util.LinkedHashMap<>();
			final String body = MigrationModelReferences.resolve(model.sql(), reference -> {
				final String name = plan.target(reference);
				if (reference.kind() == Kind.REF && name.equals(model.name()) && !unitTest.incremental()
						&& unitTest.given().keySet().stream().noneMatch(key -> key.equalsIgnoreCase(name))) {
					// The self reference sits in the isIncremental block, which is not
					// rendered when the test builds from all rows.
					return executor.identifier(name);
				}
				final MigrationModelUnitTest.Fixture fixture = unitTest.given().entrySet().stream()
						.filter(entry -> entry.getKey().equalsIgnoreCase(name)).map(java.util.Map.Entry::getValue)
						.findFirst().orElseThrow(() -> new IllegalArgumentException("Unit test " + unitTest.id()
								+ " has no fixture for " + name + ", which model " + model.name() + " reads."));
				final String identifier = executor.identifier(name);
				fixtures.putIfAbsent(name.toLowerCase(java.util.Locale.ROOT),
						identifier + " AS " + executor.fixtureRelation(fixture));
				return identifier;
			});
			final List<String> unused = unitTest.given().keySet().stream()
					.filter(name -> !fixtures.containsKey(name.toLowerCase(java.util.Locale.ROOT))).toList();
			if (!unused.isEmpty()) {
				throw new IllegalArgumentException("Unit test " + unitTest.id() + " has fixtures that model "
						+ model.name() + " does not read: " + String.join(", ", unused));
			}
			final String sql = withFixtures(body, fixtures.values());
			final java.util.Map<String, Object> parameters = new java.util.HashMap<>(model.parameters());
			if (model.isIncremental()) {
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, unitTest.incremental());
			}
			tests.add(new MigrationTransformationTest(unitTest.id(), sql, parameters, unitTest.expectedRows(),
					unitTest.ordered()));
		}
		return MigrationTransformationTestRunner.run(connection, tests, executor::prepareParameters);
	}

	/**
	 * Supplies the fixtures as common table expressions named after the references,
	 * so aliases and column qualifiers in the model keep working.
	 */
	static String withFixtures(final String sql, final java.util.Collection<String> fixtures) {
		if (fixtures.isEmpty()) {
			return sql;
		}
		final String list = String.join(",\n", fixtures);
		final int start = statementStart(sql);
		final java.util.regex.Matcher with = WITH.matcher(sql).region(start, sql.length());
		if (with.lookingAt()) {
			return sql.substring(0, with.end()) + list + ",\n" + sql.substring(with.end());
		}
		return sql.substring(0, start) + "WITH " + list + "\n" + sql.substring(start);
	}

	private static final java.util.regex.Pattern WITH = java.util.regex.Pattern.compile("WITH\\s+(?:RECURSIVE\\s+)?",
			java.util.regex.Pattern.CASE_INSENSITIVE);

	/** Index of the first token after leading whitespace and comments. */
	private static int statementStart(final String sql) {
		int i = 0;
		while (i < sql.length()) {
			if (Character.isWhitespace(sql.charAt(i))) {
				i++;
			} else if (sql.startsWith("--", i)) {
				final int end = sql.indexOf('\n', i);
				i = end < 0 ? sql.length() : end + 1;
			} else if (sql.startsWith("/*", i)) {
				final int end = sql.indexOf("*/", i + 2);
				i = end < 0 ? sql.length() : end + 2;
			} else {
				break;
			}
		}
		return i;
	}

	private static long elapsedMillis(final long startedNanos) {
		return (System.nanoTime() - startedNanos) / 1_000_000L;
	}

}
