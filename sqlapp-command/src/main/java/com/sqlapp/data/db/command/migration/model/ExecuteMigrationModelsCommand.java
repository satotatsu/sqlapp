/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.model;

import java.io.File;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.command.AbstractDataSourceCommand;
import com.sqlapp.data.db.command.migration.verification.MigrationNodeManifestIO;
import com.sqlapp.data.db.command.migration.verification.MigrationTransformationTestResult;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationTransformPlan;
import com.sqlapp.data.schemas.migration.MigrationTreeStep;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;

import lombok.Getter;
import lombok.Setter;

/**
 * Runs the unit tests of YAML-defined models, builds the models in dependency
 * order inside the connected engine and then runs data tests. Transactional
 * engines commit only on complete success; other engines retain published
 * models.
 */
@Getter
@Setter
public class ExecuteMigrationModelsCommand extends AbstractDataSourceCommand {
	/** Model YAML. */
	private File configurationFile;
	/**
	 * Optional state artifact. It is written after every model was built and is the
	 * comparison baseline of {@link #modifiedOnly}.
	 */
	private File stateFile;
	/**
	 * Build only models changed since {@link #stateFile} and their downstream
	 * models.
	 */
	private boolean modifiedOnly;
	/** Run unit tests before building; a failed test prevents every build. */
	private boolean unitTestsEnabled = true;
	/** Run unit tests only and build nothing. */
	private boolean testOnly;
	/**
	 * Run the data tests of the built models after a complete build. A failed ERROR
	 * test fails the command; models roll back only on transactional engines.
	 */
	private boolean dataTestsEnabled = true;
	/**
	 * Rebuild incremental models from all rows. Required when the definitions they
	 * are computed from changed since their tables were built.
	 */
	private boolean fullRefresh;
	/**
	 * Optional transfer name mapping written after every model was built. It
	 * carries the declared column types of table models, so that a transfer from
	 * the engine creates target tables with those types; the engine does not keep
	 * string lengths. The file is replaced on every complete build.
	 */
	private File targetMappingFile;

	/**
	 * Fail before opening a connection when model SQL reads a relation without a
	 * reference. The YAML key {@code strictReferences} turns this on as well.
	 */
	private boolean strictReferences;

	/**
	 * How an engine that keeps existing tables refills them when a model is rebuilt
	 * from all rows. AUTO (default) selects the engine's safe operation: TRUNCATE
	 * on PostgreSQL and DELETE on YugabyteDB/CockroachDB. Explicit unsupported
	 * operations are rejected before output changes.
	 */
	private MigrationModelExecutionSettings.Replacement replacement = MigrationModelExecutionSettings.Replacement.AUTO;

	/**
	 * Longest wait for one lock inside the run transaction, or null for the engine
	 * default (3 seconds on PostgreSQL). It does not limit how long locks are held.
	 */
	private java.time.Duration lockTimeout;

	/**
	 * Drop and recreate an output whose kind or structure changed, together with
	 * the selected sqlapp-managed views that depend on it. Objects that sqlapp does
	 * not recreate, such as indexes, grants and comments, are lost; they are logged
	 * before the run (see {@link #getRebuildReview()}) and in the model results.
	 * Off by default: such a change then fails before any output changes.
	 * PostgreSQL only.
	 */
	private boolean rebuildStructure;

	/**
	 * Directories and jar files with the Java work classes of the YAML
	 * {@code steps}, loaded by a child class loader of sqlapp's. Only these entries
	 * are covered by the step fingerprints: change a step's version when logic on
	 * sqlapp's own class path changes. Entries must not contain sqlapp classes.
	 */
	private List<File> stepClasspath = List.of();

	/** Structural rebuilds reviewed before the last run; empty when none. */
	@lombok.Setter(lombok.AccessLevel.NONE)
	private List<String> rebuildReview = List.of();

	private List<MigrationTransformationTestResult> unitTestResults = List.of();
	/**
	 * Relations that model SQL reads by name without {@code /*$ref*&#47;} or
	 * {@code /*$source*&#47;}; see
	 * {@link com.sqlapp.data.schemas.migration.MigrationModelPlan#warnings()}.
	 */
	private List<String> warnings = List.of();
	private MigrationModelRunner.Result result;
	/** The commit last sent by this run; see {@link #getUncertainCommit()}. */
	@lombok.Getter(lombok.AccessLevel.NONE)
	private MigrationModelRunner.CommitAttempt commitAttempt;
	/**
	 * The commit whose acknowledgement was lost, sent after every model was built
	 * and every ERROR data test passed; null otherwise.
	 */
	@lombok.Setter(lombok.AccessLevel.NONE)
	private MigrationModelRunner.CommitAttempt uncertainCommit;
	private MigrationModelDataTests.Results dataTestResults;

	@Override
	protected void doRun() {
		unitTestResults = List.of();
		warnings = List.of();
		result = null;
		dataTestResults = null;
		commitAttempt = null;
		uncertainCommit = null;
		rebuildReview = List.of();
		if (getDataSource() == null) {
			throw new CommandException("Migration model data source is required.");
		}
		if (testOnly && !unitTestsEnabled) {
			throw new CommandException("testOnly requires unitTestsEnabled.");
		}
		try (var stepClasses = stepClasses()) {
			run(new MigrationModelConfigurationResolver(stepClasses).resolve(configurationFile));
		}
	}

	private MigrationStepClasses stepClasses() {
		try {
			return new MigrationStepClasses(stepClasspath);
		} catch (IllegalArgumentException | java.io.UncheckedIOException e) {
			throw new CommandException("Invalid stepClasspath: " + e.getMessage(), e);
		}
	}

	private void run(final MigrationModelConfigurationResolver.Resolution resolved) {
		final var plan = resolved.plan();
		final var transform = resolved.transform();
		warnings = plan.warnings();
		if (!warnings.isEmpty() && (strictReferences || resolved.strictReferences())) {
			throw new CommandException("Model SQL reads relations without references (strictReferences):"
					+ System.lineSeparator() + "  " + String.join(System.lineSeparator() + "  ", warnings));
		}
		for (final String warning : warnings) {
			info("WARNING: ", warning);
		}
		final List<MigrationTransformPlan.Node> selected;
		if (modifiedOnly && !testOnly) {
			if (stateFile == null || !stateFile.isFile()) {
				throw new CommandException("modifiedOnly requires an existing stateFile"
						+ (stateFile == null ? "." : ": " + stateFile.getAbsolutePath())
						+ " Run once without modifiedOnly to create it.");
			}
			final Set<String> names = transform
					.modifiedAndDownstream(new MigrationNodeManifestIO().read(stateFile.toPath()));
			selected = transform.nodes().stream().filter(node -> names.contains(node.name())).toList();
			info("Modified and downstream migration models: ",
					selected.stream().map(MigrationTransformPlan.Node::name).toList());
			for (final var node : selected) {
				if (node instanceof MigrationTransformPlan.StepNode step
						&& step.step().replacement() == MigrationTreeStep.Replacement.APPEND) {
					warn("Migration step " + step.name() + " appends: building it again adds its rows again.");
				}
			}
		} else {
			selected = transform.nodes();
		}
		final List<MigrationModel> selectedModels = selected.stream()
				.filter(MigrationTransformPlan.ModelNode.class::isInstance)
				.map(node -> ((MigrationTransformPlan.ModelNode) node).model()).toList();
		executeNoTranAndClose(getDataSource(), connection -> {
			if (unitTestsEnabled) {
				try {
					unitTestResults = MigrationModelRunner.test(connection, plan, resolved.unitTests());
				} catch (IllegalArgumentException e) {
					throw new CommandException("Invalid migration model unit test: " + e.getMessage(), e);
				}
				final var mismatches = unitTestResults.stream().filter(test -> !test.match()).toList();
				if (!mismatches.isEmpty()) {
					final StringBuilder message = new StringBuilder("Migration model unit tests failed:");
					for (final var mismatch : mismatches) {
						message.append(System.lineSeparator()).append("  ").append(mismatch.id()).append(": expected ")
								.append(mismatch.expectedRows()).append(" but was ").append(mismatch.actualRows());
					}
					throw new CommandException(message.toString());
				}
				info("Migration model unit tests passed: ", unitTestResults.size());
			}
			if (testOnly) {
				return;
			}
			// Every data test runs, also with modifiedOnly: a changed test must run even
			// when its model was not rebuilt. The executor declares transaction support.
			final var settings = new MigrationModelExecutionSettings(replacement, lockTimeout, rebuildStructure);
			if (rebuildStructure) {
				rebuildReview = MigrationModelRunner.review(connection, selectedModels, settings);
				info("Migration model structural rebuilds: ",
						rebuildReview.isEmpty() ? "none known before the run" : rebuildReview.size());
				for (final String line : rebuildReview) {
					warn("Migration model " + line);
				}
			}
			try {
				result = MigrationModelRunner.run(connection, transform, selected,
						new MigrationModelRunner.Options(fullRefresh,
								dataTestsEnabled ? resolved.dataTests() : List.of(), settings, this::beforeCommit));
			} catch (final MigrationModelTransactionException e) {
				if (e.outcome() == MigrationModelTransactionException.Outcome.COMMIT_UNCERTAIN && commitAttempt != null
						&& commitAttempt.attemptId().equals(e.attemptId())) {
					uncertainCommit = commitAttempt;
				}
				if (e.result() == null) {
					// No state file, target mapping or publication follows an unknown outcome.
					throw new CommandException(e.getMessage(), e);
				}
				// The outcome is known; only the connection is unusable.
				warn(e.getMessage());
				result = e.result();
			}
			dataTestResults = dataTestsEnabled ? result.dataTests() : null;
			for (final var model : result.models()) {
				final Object kind = model.isTreeStep()
						? ((MigrationTransformPlan.StepNode) transform.node(model.name())).step().replacement()
						: model.materialization();
				info(model.isTreeStep() ? "Migration step " : "Migration model ", model.name(), " [", kind, "] ",
						model.status(), " ", model.elapsedMillis(), "ms",
						model.message() == null ? "" : " " + model.message());
			}
			if (dataTestResults != null) {
				for (final var test : dataTestResults.tests()) {
					info("Migration model data test ", test.id(), " ", test.status(),
							test.message() == null ? "" : " " + test.message());
				}
				info("Migration model data tests ", dataTestResults.summary());
			}
			if (!result.failures().isEmpty()) {
				final StringBuilder message = new StringBuilder(result.transactional()
						? "Migration models failed; every model of the run was rolled back:"
						: "Migration models failed; earlier publications remain and the failed publication may need inspection before retry:");
				for (final var failure : result.failures()) {
					message.append(System.lineSeparator()).append("  ").append(failure.name()).append(": ")
							.append(failure.message());
				}
				throw new CommandException(message.toString());
			}
			if (!result.isSuccess()) {
				final StringBuilder message = new StringBuilder(result.transactional()
						? "Migration model data tests failed; every model of the run was rolled back:"
						: "Migration model data tests failed; published models remain available and were not rolled back:");
				for (final var test : dataTestResults.tests()) {
					if (test.status() != MigrationModelDataTests.Status.PASS
							&& test.status() != MigrationModelDataTests.Status.WARN) {
						message.append(System.lineSeparator()).append("  ").append(test.id()).append(": ")
								.append(test.message());
					}
				}
				throw new CommandException(message.toString());
			}
		});
		if (!testOnly && targetMappingFile != null && result != null && result.isSuccess()) {
			MigrationModelTargetMapping.write(targetMappingFile.toPath(), plan);
			info("Migration model target mapping: ", targetMappingFile.getAbsolutePath());
		}
		if (!testOnly && stateFile != null && result != null && result.isSuccess()) {
			new MigrationNodeManifestIO().write(stateFile.toPath(), transform.nodeManifest());
			info("Migration model state: ", stateFile.getAbsolutePath());
		}
	}

	/**
	 * Logs the run and transaction IDs before the commit is sent, so that an
	 * operator can look up the outcome if the acknowledgement is lost.
	 */
	private void beforeCommit(final MigrationModelRunner.CommitAttempt attempt) {
		commitAttempt = attempt;
		final var evidence = attempt.evidence();
		if (evidence == null || evidence.transactionId() == null) {
			info("Migration model run ", attempt.runId(), " attempt ", attempt.attemptId(), " committing");
			return;
		}
		info("Migration model run ", attempt.runId(), " attempt ", attempt.attemptId(), " committing transaction ",
				evidence.transactionId(), " (", evidence.transactionIdType(), ") on ", evidence.product(), " ",
				evidence.serverVersion(), ", replacement ", evidence.replacement(), ", lock timeout ",
				evidence.lockTimeoutMillis(), "ms",
				evidence.statusQuery() == null ? "" : "; outcome query: " + evidence.statusQuery());
	}
}
