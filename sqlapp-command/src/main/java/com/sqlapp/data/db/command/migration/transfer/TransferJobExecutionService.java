/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

import javax.sql.DataSource;

import com.sqlapp.data.db.command.migration.bulk.BulkMigrationJobConfigurationEditorIO;
import com.sqlapp.data.db.command.migration.bulk.ExecuteBulkMigrationJobCommand;
import com.sqlapp.data.db.command.migration.internal.BoundedMigrationFile;
import com.sqlapp.data.db.command.migration.schema.MigrationPlan.DatabaseIdentity;
import com.sqlapp.data.db.command.migration.schema.MigrationPlanCommand;
import com.sqlapp.jdbc.bulk.BulkMigrationJobListener;
import com.sqlapp.jdbc.bulk.BulkMigrationJobResult;
import com.sqlapp.jdbc.bulk.BulkMigrationJobVerificationResult;
import com.sqlapp.jdbc.bulk.ChunkedBulkMigrationListener;
import com.sqlapp.jdbc.bulk.ChunkedBulkMigrationProgress;

/**
 * Shared explicit review/execute entry; uses existing copy and verification
 * semantics.
 */
public final class TransferJobExecutionService {
	public record Review(Path definitionFile, TransferJobPreparationService.Prepared prepared,
			DatabaseIdentity sourceIdentity, DatabaseIdentity targetIdentity, TransferStagedReplacement.Plan staging,
			boolean stagingBuffer, TransferTableReplacement.Plan tableReplacement) {
		public Review(Path definitionFile, TransferJobPreparationService.Prepared prepared,
				DatabaseIdentity sourceIdentity, DatabaseIdentity targetIdentity,
				TransferStagedReplacement.Plan staging, boolean stagingBuffer) {
			this(definitionFile, prepared, sourceIdentity, targetIdentity, staging, stagingBuffer, null);
		}

		public Review(Path definitionFile, TransferJobPreparationService.Prepared prepared,
				DatabaseIdentity sourceIdentity, DatabaseIdentity targetIdentity) {
			this(definitionFile, prepared, sourceIdentity, targetIdentity, null, false);
		}

		public Review {
			definitionFile = Objects.requireNonNull(definitionFile, "definitionFile").toAbsolutePath().normalize();
			Objects.requireNonNull(prepared, "prepared");
			Objects.requireNonNull(sourceIdentity, "sourceIdentity");
			Objects.requireNonNull(targetIdentity, "targetIdentity");
		}
	}

	public enum Phase {
		REVALIDATION, SCHEMA_PREPARATION, COPY, VERIFICATION, FINALIZATION, COMPLETE
	}

	/**
	 * Failure outcomes retain copy results and committed progress; they do not
	 * imply rollback.
	 */
	public record Outcome(TransferJobPreparationService.Prepared prepared, Phase phase,
			BulkMigrationJobResult copyResult, BulkMigrationJobVerificationResult verificationResult,
			List<String> completedTasks, Map<String, ChunkedBulkMigrationProgress> committedProgress,
			String stoppedTaskId, TransferSchemaPreparation.Progress schemaPreparation,
			TransferFailureDiagnostic failureDiagnostic, TransferStagedReplacement.Status staging,
			List<com.sqlapp.jdbc.bulk.GeneratedKeyCounters.Result> generatedKeyCounters,
			TransferTableReplacement.Status tableReplacement) {
		public Outcome(TransferJobPreparationService.Prepared prepared, Phase phase, BulkMigrationJobResult copyResult,
				BulkMigrationJobVerificationResult verificationResult, List<String> completedTasks,
				Map<String, ChunkedBulkMigrationProgress> committedProgress, String stoppedTaskId,
				TransferSchemaPreparation.Progress schemaPreparation, TransferFailureDiagnostic failureDiagnostic,
				TransferStagedReplacement.Status staging,
				List<com.sqlapp.jdbc.bulk.GeneratedKeyCounters.Result> generatedKeyCounters) {
			this(prepared, phase, copyResult, verificationResult, completedTasks, committedProgress, stoppedTaskId,
					schemaPreparation, failureDiagnostic, staging, generatedKeyCounters, null);
		}

		public Outcome(TransferJobPreparationService.Prepared prepared, Phase phase, BulkMigrationJobResult copyResult,
				BulkMigrationJobVerificationResult verificationResult, List<String> completedTasks,
				Map<String, ChunkedBulkMigrationProgress> committedProgress, String stoppedTaskId,
				TransferSchemaPreparation.Progress schemaPreparation, TransferFailureDiagnostic failureDiagnostic,
				TransferStagedReplacement.Status staging) {
			this(prepared, phase, copyResult, verificationResult, completedTasks, committedProgress, stoppedTaskId,
					schemaPreparation, failureDiagnostic, staging, List.of());
		}

		public Outcome(TransferJobPreparationService.Prepared prepared, Phase phase, BulkMigrationJobResult copyResult,
				BulkMigrationJobVerificationResult verificationResult, List<String> completedTasks,
				Map<String, ChunkedBulkMigrationProgress> committedProgress, String stoppedTaskId,
				TransferSchemaPreparation.Progress schemaPreparation, TransferFailureDiagnostic failureDiagnostic) {
			this(prepared, phase, copyResult, verificationResult, completedTasks, committedProgress, stoppedTaskId,
					schemaPreparation, failureDiagnostic, null);
		}

		public Outcome(TransferJobPreparationService.Prepared prepared, Phase phase, BulkMigrationJobResult copyResult,
				BulkMigrationJobVerificationResult verificationResult, List<String> completedTasks,
				Map<String, ChunkedBulkMigrationProgress> committedProgress, String stoppedTaskId,
				TransferSchemaPreparation.Progress schemaPreparation) {
			this(prepared, phase, copyResult, verificationResult, completedTasks, committedProgress, stoppedTaskId,
					schemaPreparation, null);
		}

		public Outcome(TransferJobPreparationService.Prepared prepared, Phase phase, BulkMigrationJobResult copyResult,
				BulkMigrationJobVerificationResult verificationResult, List<String> completedTasks,
				Map<String, ChunkedBulkMigrationProgress> committedProgress, String stoppedTaskId) {
			this(prepared, phase, copyResult, verificationResult, completedTasks, committedProgress, stoppedTaskId,
					new TransferSchemaPreparation.Progress(List.of(), 0, null, prepared.warnings()));
		}

		public Outcome {
			completedTasks = List.copyOf(completedTasks);
			committedProgress = Map.copyOf(committedProgress);
			generatedKeyCounters = generatedKeyCounters == null ? List.of() : List.copyOf(generatedKeyCounters);
		}
	}

	public static final class ExecutionException extends IllegalStateException {
		private static final long serialVersionUID = 1L;
		private final Outcome outcome;

		private ExecutionException(Outcome outcome) {
			super("Transfer failed during " + outcome.phase() + ". "
					+ (outcome.failureDiagnostic() == null ? ""
							: outcome.failureDiagnostic().reason() + " "
									+ outcome.failureDiagnostic().technicalDetails() + ". ")
					+ (outcome.tableReplacement() != null
							? "Per-table publications may remain; inspect table states and UUIDs before retry. "
									+ (outcome.tableReplacement().journalCurrent() ? ""
											: "Publication journal is unavailable or stale; inspect the retained outcome. ")
							: outcome.staging() != null ? outcome.staging().state().summary() + " "
									: "Inspect the outcome before retrying; " + (outcome.prepared().job()
											.configuration().dataMode() == TransferJobConfiguration.DataMode.SCHEMA_ONLY
													? "created objects may remain. "
													: "committed copy work may remain. "))
					+ "Raw driver exceptions are omitted from this exception.");
			this.outcome = outcome;
		}

		public Outcome outcome() {
			return outcome;
		}
	}

	/** Read-only preparation bound to the actual source/target connections used. */
	public Review review(Path jobFile, Map<String, ? extends DataSource> connections, Path workspace)
			throws java.io.IOException {
		return review(jobFile, connections, workspace, null);
	}

	/** Optional manual SQL draft alongside the unchanged review/audit model. */
	public record SqlReview(Review review, String schemaSqlDraft) {
		public SqlReview {
			Objects.requireNonNull(review, "review");
		}
	}

	public SqlReview reviewWithSqlDraft(Path jobFile, Map<String, ? extends DataSource> connections, Path workspace)
			throws java.io.IOException {
		final var draft = new java.util.concurrent.atomic.AtomicReference<String>();
		return new SqlReview(review(jobFile, connections, workspace, draft::set), draft.get());
	}

	private Review review(Path jobFile, Map<String, ? extends DataSource> connections, Path workspace,
			java.util.function.Consumer<String> draft) throws java.io.IOException {
		return review(jobFile, connections, workspace, draft, false);
	}

	Review reviewBuffer(Path jobFile, Map<String, ? extends DataSource> connections, Path workspace)
			throws java.io.IOException {
		return review(jobFile, connections, workspace, null, true);
	}

	private Review review(Path jobFile, Map<String, ? extends DataSource> connections, Path workspace,
			java.util.function.Consumer<String> draft, boolean stagingBuffer) throws java.io.IOException {
		final var definition = new TransferJobConfigurationIO().read(jobFile);
		final var bindings = bindings(definition.configuration(), connections, null, null);
		final var prepared = new TransferJobPreparationService().prepare(jobFile, bindings.connections(), workspace,
				draft, stagingBuffer);
		if (!definition.fingerprint().equals(prepared.job().fingerprint()))
			throw new IllegalArgumentException("Transfer definition changed during review. Review it again.");
		var review = new Review(jobFile, prepared, bindings.source().identity, bindings.target().identity, null,
				stagingBuffer);
		if (definition.configuration()
				.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.TABLE_REPLACE) {
			var plan = TransferTableReplacement.prepare(review, bindings.connections());
			return new Review(jobFile, prepared, review.sourceIdentity(), review.targetIdentity(), null, false, plan);
		}
		// INCREMENTAL replaces the window of each table the same way.
		if (definition.configuration()
				.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.STAGED_REPLACE
				|| definition.configuration()
						.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.INCREMENTAL) {
			var staging = TransferStagedReplacement.prepare(review, bindings.connections());
			if (draft != null)
				draft.accept(TransferStagedReplacement.sqlDraft(review, staging));
			return new Review(jobFile, prepared, review.sourceIdentity(), review.targetIdentity(), staging, false);
		}
		return review;
	}

	/**
	 * Explicit write boundary. GUI callers confirm the Review first; headless
	 * callers authorize this invocation themselves. Revalidates everything and
	 * never resumes or resets an existing target automatically. DataSources remain
	 * caller-owned.
	 */
	public Outcome execute(Review review, Map<String, ? extends DataSource> connections) {
		Objects.requireNonNull(review, "review");
		if (review.prepared().job().configuration()
				.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.TABLE_REPLACE) {
			if (review.tableReplacement() == null)
				throw failed(new Outcome(review.prepared(), Phase.REVALIDATION, null, null, List.of(), Map.of(), null));
			return TransferTableReplacement.execute(review, connections);
		}
		if (review.staging() != null)
			return TransferStagedReplacement.execute(review, connections);
		if (review.prepared().job().configuration()
				.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.STAGED_REPLACE
				|| review.prepared().job().configuration()
						.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.INCREMENTAL)
			throw failed(new Outcome(review.prepared(), Phase.REVALIDATION, null, null, List.of(), Map.of(), null));
		final com.sqlapp.jdbc.bulk.BulkMigrationJobPlan[] executedPlan = { null };
		final var command = new ExecuteBulkMigrationJobCommand() {
			@Override
			protected com.sqlapp.jdbc.bulk.BulkMigrationJobPlan prepareExecutionPlan(Connection source,
					Connection target, com.sqlapp.jdbc.bulk.BulkMigrationJobPlan plan) throws SQLException {
				try {
					return executedPlan[0] = TransferIntervalProjection.captured(plan)
							? TransferIntervalProjection.restoreChecked(plan, target)
							: TransferIntervalProjection.prepare(target, plan,
									TransferJobPreparationService.dialect(source),
									review.prepared().job().configuration().schemaMode(), false);
				} catch (SQLException failure) {
					throw failure;
				} catch (Exception failure) {
					throw new SQLException("Cannot prepare destination interval values", failure);
				}
			}
		};
		final var completed = new ArrayList<String>();
		final var progress = new LinkedHashMap<String, ChunkedBulkMigrationProgress>();
		final Phase[] phase = { Phase.REVALIDATION };
		final String[] activeTask = { null };
		final TransferSchemaPreparation.Progress[] schemaProgress = {
				new TransferSchemaPreparation.Progress(List.of(), 0, null) };
		var current = review.prepared();
		try {
			checkArtifacts(review);
			final var bindings = bindings(review.prepared().job().configuration(), connections, review.sourceIdentity(),
					review.targetIdentity());
			current = revalidate(review, bindings);
			schemaProgress[0] = new TransferSchemaPreparation.Progress(current.schemaPreparation().statements(), 0,
					null, current.warnings());
			if (!current.schemaPreparation().applicable())
				throw new IllegalArgumentException(
						"Target table conversion loses guarantees or requires a decision under compatibilityPolicy: ERROR. Review the conversion diagnostics before selecting WARN or changing the migration.");
			if (TransferSchemaChangeChecks.executionBlocked(current.job().configuration(), current.schemaPreparation()))
				throw new IllegalArgumentException(
						"Schema changes may affect existing data. Review the SQL and explicitly set allowDestructiveSchemaChanges: true before execution.");
			if (!current.schemaPreparation().statements().isEmpty()) {
				try (var target = bindings.target().getConnection()) {
					final boolean nonTransactional = TransferConnections.nonTransactionalCopy(target);
					if (current.job().configuration().dataMode() != TransferJobConfiguration.DataMode.SCHEMA_ONLY
							&& !nonTransactional
							&& (!target.getMetaData().supportsTransactions() || current.job().configuration().verify()
									&& TransferConnections.stableReadIsolation(target) == null))
						throw new IllegalArgumentException("Target transaction/verification support is insufficient.");
					if (!nonTransactional)
						target.setReadOnly(false);
					target.setAutoCommit(true);
					checkArtifacts(review);
					phase[0] = Phase.SCHEMA_PREPARATION;
					TransferSchemaPreparation.execute(target, current.schemaPreparation(), value -> {
						schemaProgress[0] = value;
						activeTask[0] = value.attemptedStatement() == null ? null
								: value.planned().get(value.attemptedStatement() - 1).taskId();
					});
				}
			}
			if (current.job().configuration().dataMode() == TransferJobConfiguration.DataMode.SCHEMA_ONLY)
				return new Outcome(current, Phase.COMPLETE, null, null, List.of(), Map.of(), null, schemaProgress[0]);
			final var execution = current;
			command.setConfigurationFile(execution.dataJob().file().toFile());
			command.setExpectedConfigurationFingerprint(execution.dataJob().fingerprint());
			command.setMaxConfigurationFileSizeBytes(1_048_576L);
			command.setMaxSchemaFileSizeBytes(16_777_216L);
			command.setCloseDataSource(false);
			command.setSourceDataSource(bindings.source());
			command.setDataSource(bindings.target());
			command.setListener(new BulkMigrationJobListener() {
				@Override
				public void onJobStarted(String fingerprint, int taskCount) {
					if (!execution.planFingerprint().equals(fingerprint))
						throw new IllegalArgumentException("Execution plan changed before job start.");
					try {
						checkArtifacts(review);
					} catch (Exception failure) {
						throw new IllegalArgumentException("Reviewed artifacts changed before job start.");
					}
					phase[0] = Phase.COPY;
				}

				@Override
				public void onTaskStarted(String taskId, int index, int count) {
					activeTask[0] = taskId;
				}

				@Override
				public void onTaskCompleted(String taskId, com.sqlapp.jdbc.bulk.ChunkedBulkMigrationResult result,
						int index, int count) {
					completed.add(taskId);
					activeTask[0] = null;
				}

				@Override
				public void onJobCompleted(BulkMigrationJobResult result) {
					if (execution.job().configuration().verify())
						phase[0] = Phase.VERIFICATION;
				}
			});
			command.setChunkListener(new ChunkedBulkMigrationListener() {
				@Override
				public void onChunkCompleted(ChunkedBulkMigrationProgress value) {
					progress.put(value.getMigrationId(), value);
				}
			});
			command.run();
			if (current.job().configuration().verify()
					&& (command.getVerificationResult() == null || !command.getVerificationResult().isMatch()))
				throw new IllegalStateException("Transfer verification did not succeed.");
			// Raise generators only after a verified copy; a failure here reports
			// FINALIZATION.
			final var counters = TransferGeneratedKeySynchronization.synchronize(current.job().configuration(),
					executedPlan[0], current.schemaPreparation().sequences(), bindings.target());
			return new Outcome(current, Phase.COMPLETE, command.getResult(), command.getVerificationResult(), completed,
					progress, null, schemaProgress[0], null, null, counters);
		} catch (Exception failure) {
			// Driver exceptions and their causes may include credentials or secret-bearing
			// URLs.
			if (command.getResult() != null && (!current.job().configuration().verify()
					|| command.getVerificationResult() != null && command.getVerificationResult().isMatch()))
				phase[0] = Phase.FINALIZATION;
			throw new ExecutionException(new Outcome(current, phase[0], command.getResult(),
					command.getVerificationResult(), completed, progress, activeTask[0], schemaProgress[0],
					TransferFailureDiagnostic.capture(failure, phase[0] == Phase.VERIFICATION
							&& command.getVerificationResult() != null && !command.getVerificationResult().isMatch())));
		}
	}

	static ExecutionException failed(Outcome outcome) {
		return new ExecutionException(outcome);
	}

	static TransferJobPreparationService.Prepared revalidate(Review review, Bindings bindings) throws Exception {
		var current = new TransferJobPreparationService().prepare(review.definitionFile(), bindings.connections(),
				review.prepared().directory().getParent(), null, review.stagingBuffer());
		if (!current.job().fingerprint().equals(review.prepared().job().fingerprint())
				|| current.dataJob() != null
						&& !current.dataJob().fingerprint().equals(review.prepared().dataJob().fingerprint())
				|| !current.planFingerprint().equals(review.prepared().planFingerprint())
				|| !current.warnings().equals(review.prepared().warnings())
				|| !current.schemaPreparation().equals(review.prepared().schemaPreparation()))
			throw new IllegalArgumentException("Definition or plan changed. Review again before executing.");
		return current;
	}

	static void checkArtifacts(Review review) throws Exception {
		final var prepared = review.prepared();
		final var io = new TransferJobConfigurationIO();
		if (!io.read(review.definitionFile()).fingerprint().equals(prepared.job().fingerprint())
				|| !io.read(prepared.job().file()).fingerprint().equals(prepared.job().fingerprint()))
			throw new IllegalArgumentException("Reviewed transfer definition changed.");
		String mappingFingerprint = null;
		if (prepared.job().configuration().mappingFile() != null) {
			var mappingIO = new TransferNameMappingIO();
			mappingFingerprint = mappingIO.read(prepared.directory().resolve(TransferNameMappingIO.CAPTURED_FILE))
					.fingerprint();
			if (!mappingFingerprint
					.equals(mappingIO.read(io.read(review.definitionFile()).mappingFile()).fingerprint()))
				throw new IllegalArgumentException("Reviewed name mapping changed.");
		}
		if (prepared.job().configuration().dataMode() == TransferJobConfiguration.DataMode.SCHEMA_ONLY) {
			if (!prepared.planFingerprint()
					.equals(TransferSchemaOnlyPreparation.fingerprint(prepared.sourceSchemaFile(),
							prepared.job().fingerprint(), prepared.schemaPreparation().fingerprint(),
							mappingFingerprint)))
				throw new IllegalArgumentException("Reviewed Schema artifact changed.");
			return;
		}
		final var bulkIO = new BulkMigrationJobConfigurationEditorIO();
		final var bulk = bulkIO.read(prepared.dataJob().file());
		if (mappingFingerprint != null)
			TransferNameMappingIO.checkDataJobPin(bulk.text(), mappingFingerprint);
		if (!bulk.fingerprint().equals(prepared.dataJob().fingerprint()))
			throw new IllegalArgumentException("Reviewed data job changed.");
		final var configuration = bulkIO.validate(bulk.text());
		if (!Objects.equals(configuration.getSchemaFingerprint(),
				BoundedMigrationFile.sha256(prepared.sourceSchemaFile(), 16_777_216L, "maxSchemaBytes", "Schema")))
			throw new IllegalArgumentException("Reviewed Schema artifact changed.");
	}

	static record Bindings(Map<String, DataSource> connections, BoundDataSource source, BoundDataSource target) {
	}

	static Bindings bindings(TransferJobConfiguration configuration, Map<String, ? extends DataSource> supplied,
			DatabaseIdentity sourceIdentity, DatabaseIdentity targetIdentity) {
		Objects.requireNonNull(supplied, "connections");
		final var from = supplied.get(configuration.source());
		final var to = supplied.get(configuration.target());
		if (from == null || to == null)
			throw new IllegalArgumentException("Both runtime connection bindings are required.");
		final var source = new BoundDataSource(from, sourceIdentity);
		final var target = configuration.source().equals(configuration.target()) ? source
				: new BoundDataSource(to, targetIdentity);
		if (target == source && !Objects.equals(sourceIdentity, targetIdentity))
			throw new IllegalArgumentException("One connection name cannot identify different reviewed databases.");
		final var connections = new LinkedHashMap<String, DataSource>();
		connections.put(configuration.source(), source);
		connections.put(configuration.target(), target);
		return new Bindings(Map.copyOf(connections), source, target);
	}

	/**
	 * Checks every borrowed connection, including those opened after fresh
	 * preparation.
	 */
	static final class BoundDataSource implements DataSource {
		private final DataSource delegate;
		private DatabaseIdentity identity;

		BoundDataSource(DataSource delegate, DatabaseIdentity identity) {
			this.delegate = delegate;
			this.identity = identity;
		}

		private Connection checked(Connection connection) throws SQLException {
			try {
				final var actual = MigrationPlanCommand.databaseIdentity(connection);
				if (identity == null)
					identity = actual;
				else if (!identity.equals(actual))
					throw new SQLException("Runtime database identity changed.");
				return connection;
			} catch (Exception failure) {
				try {
					connection.close();
				} catch (SQLException closeFailure) {
					throw new SQLException("Runtime database identity validation and connection release failed.");
				}
				throw new SQLException("Runtime database identity validation failed. Review the bindings again.");
			}
		}

		@Override
		public Connection getConnection() throws SQLException {
			return checked(delegate.getConnection());
		}

		@Override
		public Connection getConnection(String user, String password) throws SQLException {
			return checked(delegate.getConnection(user, password));
		}

		@Override
		public PrintWriter getLogWriter() throws SQLException {
			return delegate.getLogWriter();
		}

		@Override
		public void setLogWriter(PrintWriter writer) throws SQLException {
			delegate.setLogWriter(writer);
		}

		@Override
		public void setLoginTimeout(int seconds) throws SQLException {
			delegate.setLoginTimeout(seconds);
		}

		@Override
		public int getLoginTimeout() throws SQLException {
			return delegate.getLoginTimeout();
		}

		@Override
		public Logger getParentLogger() throws java.sql.SQLFeatureNotSupportedException {
			return delegate.getParentLogger();
		}

		@Override
		public <T> T unwrap(Class<T> type) throws SQLException {
			return type.isInstance(this) ? type.cast(this) : delegate.unwrap(type);
		}

		@Override
		public boolean isWrapperFor(Class<?> type) throws SQLException {
			return type.isInstance(this) || delegate.isWrapperFor(type);
		}
	}
}
