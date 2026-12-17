/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.pipeline;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import javax.sql.DataSource;

import com.sqlapp.data.db.command.AbstractDataSourceCommand;
import com.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand;
import com.sqlapp.data.db.command.migration.model.MigrationModelConfigurationResolver;
import com.sqlapp.data.db.command.migration.model.MigrationModelDataTests;
import com.sqlapp.data.db.command.migration.model.MigrationModelRunner;
import com.sqlapp.data.db.command.migration.model.MigrationModelTargetMapping;
import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.JobReport;
import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.Status;
import com.sqlapp.data.db.command.migration.schema.MigrationPlanCommand;
import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.Step;
import com.sqlapp.data.db.command.migration.pipeline.MigrationPipelineReport.StepReport;
import com.sqlapp.data.db.command.migration.transfer.TransferDatabaseCommand;
import com.sqlapp.data.db.command.migration.transfer.TransferJobConfiguration;
import com.sqlapp.data.db.command.migration.transfer.TransferJobConfigurationIO;
import com.sqlapp.data.db.command.migration.transfer.TransferNameMappingIO;
import com.sqlapp.data.db.command.migration.transfer.TransferStagedReplacement;
import com.sqlapp.jdbc.bulk.MigrationModelTransactionEvidence;
import com.sqlapp.util.JsonConverter;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.util.MessageDigests;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

/**
 * Runs load, models, data tests and publish as one job: a verified transfer
 * from the source database into the engine (optional), the model unit tests and
 * builds inside the engine, the data tests of the built models, and a verified
 * transfer of the model tables to the target database.
 * <p>
 * Without {@link #allowExecution} the command reads the definitions offline and
 * reports the fingerprint to approve. It covers the pipeline file, both
 * transfer jobs, the model YAML and every model definition. Execution requires
 * that fingerprint, and each step checks that its definition is still the
 * approved one.
 * </p>
 * <p>
 * Publishing starts only after every model of this run was built and every
 * ERROR data test passed. The declared columns of this run are written into the
 * run directory as the contract mapping of the publish transfer; the publish
 * job must not name a mapping file itself. Every run gets its own directory
 * with a report that is rewritten after each step. A failed run can be resumed
 * with {@link #setResumeRun(String)}: the new run carries over the leading
 * steps that succeeded with the definitions that are still current, and runs
 * the rest. Staging tables that a failed publish retained are dropped by the
 * next run when that replacement settled (it did not start, rolled back, or
 * committed); after an unconfirmed commit or rollback the run stops for
 * inspection.
 * </p>
 * The engine is {@link #getDataSource()}.
 */
@Getter
@Setter
public class RunMigrationPipelineCommand extends AbstractDataSourceCommand {
	private static final DateTimeFormatter RUN_ID = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'", Locale.ROOT)
			.withZone(ZoneOffset.UTC);

	private File configurationFile;
	private File workspaceDirectory;
	private String expectedConfigurationFingerprint;
	private boolean allowExecution;
	/**
	 * Rebuild incremental models from all rows; required after their definitions or
	 * the definitions they read changed.
	 */
	private boolean fullRefresh;
	/**
	 * ID of the failed run to resume. Only the latest run of the workspace can be
	 * resumed, on the same engine. The new run carries over the leading steps that
	 * succeeded there and whose definitions did not change, and runs every other
	 * step with the current, approved definitions. LOAD is carried over, and MODELS
	 * with DATA_TESTS, after successful durable publication and verification;
	 * PUBLISH always runs. Nontransactional model failures retain earlier outputs
	 * and rebuild the failed model step when resumed.
	 */
	private String resumeRun;
	/**
	 * In review only, also review each load job against the source and the engine,
	 * without copying rows: logs the windows of INCREMENTAL jobs, the other review
	 * warnings and the foreign keys across load jobs. Requires the source and the
	 * engine dataSource; nothing is written to them.
	 */
	private boolean previewLoad;
	/**
	 * Fail the MODELS step before building when model SQL reads a relation without
	 * a reference; see
	 * {@link ExecuteMigrationModelsCommand#setStrictReferences(boolean)}.
	 */
	private boolean strictReferences;
	/**
	 * Replacement of existing model tables in the MODELS step; see
	 * {@link ExecuteMigrationModelsCommand#setReplacement}.
	 */
	private com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement replacement = com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement.AUTO;
	/**
	 * Lock wait limit of the MODELS step, or null for the engine default; see
	 * {@link ExecuteMigrationModelsCommand#setLockTimeout}.
	 */
	private java.time.Duration lockTimeout;
	/**
	 * Let the MODELS step rebuild outputs whose kind or structure changed; see
	 * {@link ExecuteMigrationModelsCommand#setRebuildStructure(boolean)}. It is
	 * part of the configuration fingerprint, so approving the fingerprint approves
	 * the rebuilds. In review only, with the engine dataSource, the rebuilds known
	 * from the catalog and what they lose are listed.
	 */
	private boolean rebuildStructure;
	/**
	 * Class path of the Java work of tree steps in the model YAML; see
	 * {@link ExecuteMigrationModelsCommand#setStepClasspath}. Its digest is part of
	 * the configuration fingerprint.
	 */
	private List<java.io.File> stepClasspath = List.of();
	/** Rebuild review lines of the last review; see {@link #rebuildStructure}. */
	@Setter(AccessLevel.NONE)
	private List<String> modelRebuildReview = List.of();
	private DataSource sourceDataSource;
	private DataSource targetDataSource;
	@Setter(AccessLevel.NONE)
	private String configurationFingerprint;
	/** Detail of the running step that is kept when it fails. */
	@Getter(AccessLevel.NONE)
	@Setter(AccessLevel.NONE)
	private String stepNote;
	@Setter(AccessLevel.NONE)
	private Path runDirectory;
	@Setter(AccessLevel.NONE)
	private Path reportFile;
	@Setter(AccessLevel.NONE)
	private MigrationPipelineReport report;

	/** Definitions read for one validation, with their fingerprints. */
	public record Inputs(MigrationPipelineConfiguration.Snapshot pipeline,
			List<TransferJobConfigurationIO.Snapshot> loads, String modelsFingerprint,
			MigrationModelConfigurationResolver.Resolution models, TransferJobConfigurationIO.Snapshot publish,
			String fingerprint) {
		public Inputs {
			loads = List.copyOf(loads);
		}

		/**
		 * Fingerprint of the load jobs: that of the only one, or of all in order; null
		 * without.
		 */
		public String loadFingerprint() {
			if (loads.isEmpty()) {
				return null;
			}
			if (loads.size() == 1) {
				return loads.get(0).fingerprint();
			}
			return "sha256:" + MessageDigests.SHA256.checksumAsString(String
					.join("\n",
							loads.stream().map(load -> load.file().getFileName() + " " + load.fingerprint()).toList())
					.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		}

		/** File name by which a report names a load job. */
		String loadName(final int index) {
			return pipeline.configuration().load().get(index);
		}
	}

	/**
	 * Reads and checks every definition without connecting, and computes the
	 * fingerprint to approve.
	 */
	public Inputs validateInputs() throws IOException {
		if (configurationFile == null) {
			throw new IllegalArgumentException("configurationFile is required.");
		}
		if (allowExecution && (expectedConfigurationFingerprint == null
				|| !expectedConfigurationFingerprint.matches("sha256:[0-9a-f]{64}"))) {
			throw new IllegalArgumentException(
					"Executing requires an expectedConfigurationFingerprint (sha256:<64 lowercase hex digits>).");
		}
		final var pipeline = MigrationPipelineConfiguration.read(configurationFile.toPath());
		final var io = new TransferJobConfigurationIO();
		final var loads = new ArrayList<TransferJobConfigurationIO.Snapshot>();
		final var loaded = new java.util.HashMap<String, String>();
		for (final Path file : pipeline.load()) {
			final var load = io.read(file);
			checkTransfer("load", load);
			for (final String table : load.configuration().tables()) {
				final String key = (load.configuration().targetSchema() == null ? ""
						: load.configuration().targetSchema() + ".") + table;
				final String other = loaded.putIfAbsent(key.toUpperCase(Locale.ROOT), file.getFileName().toString());
				if (other != null) {
					throw new IllegalArgumentException("Table " + table + " is loaded by more than one load job: "
							+ other + " and " + file.getFileName() + ".");
				}
			}
			loads.add(load);
		}
		final var publish = io.read(pipeline.publish());
		checkTransfer("publish", publish);
		if (publish.configuration().mappingFile() != null) {
			throw new IllegalArgumentException("The publish job must not set mappingFile: the pipeline passes the"
					+ " declared columns of the run as the mapping.");
		}
		final var models = resolveModels(pipeline.models());
		final String modelsFingerprint = modelsFingerprint(pipeline.models(), models);
		final String text = String.join("\n", "pipeline " + pipeline.fingerprint(),
				"load " + (loads.isEmpty() ? "-"
						: String.join(" ",
								loads.stream().map(TransferJobConfigurationIO.Snapshot::fingerprint).toList())),
				"models " + modelsFingerprint, "publish " + publish.fingerprint())
				+ (rebuildStructure ? "\nmodels rebuildStructure" : "");
		return new Inputs(pipeline, loads, modelsFingerprint, models, publish, "sha256:"
				+ MessageDigests.SHA256.checksumAsString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
	}

	private static void checkTransfer(final String step, final TransferJobConfigurationIO.Snapshot job) {
		final var configuration = job.configuration();
		if (configuration.dataMode() != null
				&& configuration.dataMode() != TransferJobConfiguration.DataMode.JDBC_DIRECT) {
			throw new IllegalArgumentException("The " + step + " job must copy rows directly (dataMode: JDBC_DIRECT).");
		}
		if (Boolean.FALSE.equals(configuration.verify())) {
			throw new IllegalArgumentException(
					"The " + step + " job must verify the copied rows; remove verify: false.");
		}
	}

	private static String modelsFingerprint(final Path file,
			final MigrationModelConfigurationResolver.Resolution models) throws IOException {
		// The transform fingerprint covers the models and every step, with its class
		// path digest.
		return "sha256:" + MessageDigests.SHA256
				.checksumAsString((MessageDigests.SHA256.checksumAsString(Files.readAllBytes(file)) + "\n"
						+ models.transform().fingerprint()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	/**
	 * Resolves the model YAML with its step classes. The classes are only loaded
	 * and checked here, never initialized; the MODELS step loads them again.
	 */
	private MigrationModelConfigurationResolver.Resolution resolveModels(final Path file) {
		final com.sqlapp.data.db.command.migration.model.MigrationStepClasses classes;
		try {
			classes = new com.sqlapp.data.db.command.migration.model.MigrationStepClasses(stepClasspath);
		} catch (java.io.UncheckedIOException e) {
			throw new IllegalArgumentException("Invalid stepClasspath: " + e.getMessage(), e);
		}
		try (classes) {
			return new MigrationModelConfigurationResolver(classes).resolve(file.toFile());
		}
	}

	@Override
	protected void doRun() {
		configurationFingerprint = null;
		stepNote = null;
		carriedLoadJobs = List.of();
		loadPreview = List.of();
		runDirectory = null;
		reportFile = null;
		report = null;
		try {
			runPipeline();
		} finally {
			if (isCloseDataSource()) {
				close(sourceDataSource);
				if (targetDataSource != sourceDataSource) {
					close(targetDataSource);
				}
				if (getDataSource() != sourceDataSource && getDataSource() != targetDataSource) {
					close(getDataSource());
				}
			}
		}
	}

	private void runPipeline() {
		final Inputs inputs;
		try {
			inputs = validateInputs();
		} catch (IOException e) {
			throw new CommandException("Migration pipeline definitions cannot be read: " + e.getMessage(), e);
		}
		configurationFingerprint = inputs.fingerprint();
		info("Migration pipeline fingerprint: ", configurationFingerprint);
		if (!allowExecution) {
			if (previewLoad) {
				previewLoad(inputs);
			}
			modelRebuildReview = List.of();
			if (rebuildStructure) {
				reviewModelRebuilds(inputs);
			}
			info("Migration pipeline review only; set allowExecution and expectedConfigurationFingerprint to run it.");
			return;
		}
		if (!configurationFingerprint.equals(expectedConfigurationFingerprint)) {
			throw new IllegalArgumentException("Migration pipeline definitions changed. Review them again.");
		}
		if (workspaceDirectory == null || getDataSource() == null || targetDataSource == null
				|| !inputs.loads().isEmpty() && sourceDataSource == null) {
			throw new IllegalArgumentException("workspaceDirectory, the engine dataSource, targetDataSource and,"
					+ " with a load job, sourceDataSource are required.");
		}
		final String engineIdentity;
		try (var connection = getDataSource().getConnection()) {
			final var executor = com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver.resolve(connection);
			if (!inputs.models().transform().steps().isEmpty() && !executor.supportsTreeSteps()) {
				throw new IllegalArgumentException(
						"The model YAML has tree steps, which this engine does not run;" + " use a PostgreSQL engine.");
			}
			if (!executor.supportsTransactions()) {
				executor.validateModels(connection, inputs.models().plan().models());
				for (var load : inputs.loads())
					if (load.configuration()
							.effectiveTargetPreparation() != TransferJobConfiguration.TargetPreparation.REQUIRE_EMPTY
							&& load.configuration()
									.effectiveTargetPreparation() != TransferJobConfiguration.TargetPreparation.TABLE_REPLACE)
						throw new IllegalArgumentException(
								"A nontransactional engine supports only REQUIRE_EMPTY or TABLE_REPLACE LOAD jobs; STAGED_REPLACE and incremental LOAD require transactions.");
				info("Migration pipeline engine uses per-model publication; no run-wide rollback or shared snapshot.");
			}
			engineIdentity = MigrationPlanCommand.databaseIdentity(connection).connectionFingerprint();
		} catch (java.sql.SQLException e) {
			throw new CommandException(
					"The engine cannot be reached (" + e.getClass().getName() + ", SQLSTATE " + e.getSQLState() + ").",
					e);
		}
		final var carried = resumeRun == null ? java.util.Map.<Step, StepReport>of()
				: carriedSteps(inputs, engineIdentity);
		if (fullRefresh && carried.containsKey(Step.MODELS)) {
			throw new IllegalArgumentException("fullRefresh rebuilds the models, but run " + resumeRun
					+ " already built them with the current definitions. Run the pipeline without resumeRun.");
		}
		final String runId = RUN_ID.format(Instant.now()) + "-" + UUID.randomUUID().toString().substring(0, 8);
		try {
			runDirectory = Files.createDirectories(workspaceDirectory.toPath().resolve(runId));
			reportFile = runDirectory.resolve("pipeline-report.json");
			final List<StepReport> steps = new ArrayList<>(
					List.of(loadReport(inputs), StepReport.of(Step.MODELS, Status.NOT_RUN),
							StepReport.of(Step.DATA_TESTS,
									inputs.models().dataTests().isEmpty() ? Status.SKIPPED : Status.NOT_RUN),
							StepReport.of(Step.PUBLISH, Status.NOT_RUN)));
			steps.replaceAll(step -> carried.getOrDefault(step.step(), step));
			report = new MigrationPipelineReport(1, runId, configurationFingerprint, Status.RUNNING, steps,
					engineIdentity, resumeRun);
			report.write(reportFile);
		} catch (IOException e) {
			throw new CommandException("Migration pipeline run directory cannot be written: " + e.getMessage(), e);
		}
		info("Migration pipeline run: ", runDirectory);
		if (resumeRun != null) {
			info("Migration pipeline resumes run ", resumeRun,
					carried.isEmpty() ? "; no step is carried over" : "; carried over: " + carried.keySet(),
					carriedLoadJobs.isEmpty() || carried.containsKey(Step.LOAD) ? ""
							: "; load jobs carried over: " + carriedLoadJobs.stream().map(JobReport::file).toList());
		}
		if (inputs.loads().size() == 1 && !carried.containsKey(Step.LOAD)) {
			step(Step.LOAD, inputs.loadFingerprint(), () -> {
				// A staged load (STAGED_REPLACE, INCREMENTAL) retains its stages on failure.
				final String note = releaseRetainedStage(Step.LOAD, null, getDataSource());
				final Outcome outcome = transfer(inputs.loads().get(0).file(), inputs.loads().get(0).fingerprint(),
						sourceDataSource, getDataSource(), runDirectory.resolve("load"));
				return note == null ? outcome
						: new Outcome(outcome.reviewFile(), outcome.resultFile(), outcome.detail() + ", " + note);
			});
		} else if (inputs.loads().size() > 1 && !carried.containsKey(Step.LOAD)) {
			step(Step.LOAD, inputs.loadFingerprint(), () -> loadJobs(inputs));
		}
		// Transactional engines commit models with data tests. Other engines retain
		// publications on failure; target publication still waits for every test.
		if (!carried.containsKey(Step.MODELS)) {
			step(Step.MODELS, inputs.modelsFingerprint(), () -> models(inputs));
		}
		step(Step.PUBLISH, inputs.publish().fingerprint(), () -> publish(inputs));
		finish(Status.SUCCEEDED);
		info("Migration pipeline completed: ", reportFile);
	}

	/**
	 * Steps of {@link #resumeRun} to carry over: the leading steps that succeeded
	 * with the current definitions, LOAD and then MODELS with DATA_TESTS.
	 */
	private java.util.Map<Step, StepReport> carriedSteps(final Inputs inputs, final String engineIdentity) {
		if (!resumeRun.matches("\\d{8}T\\d{9}Z-[0-9a-f]{8}")) {
			throw new IllegalArgumentException("resumeRun must be a run ID, such as 20261129T073000123Z-1a2b3c4d.");
		}
		final List<String> runs;
		try (var stream = Files.list(workspaceDirectory.toPath())) {
			runs = stream.filter(run -> Files.isRegularFile(run.resolve("pipeline-report.json")))
					.map(run -> run.getFileName().toString()).sorted().toList();
		} catch (IOException e) {
			throw new CommandException("The pipeline workspace cannot be read: " + e.getMessage(), e);
		}
		if (!runs.contains(resumeRun)) {
			throw new IllegalArgumentException("Run " + resumeRun + " is not in the workspace.");
		}
		if (!runs.getLast().equals(resumeRun)) {
			// A later run can have changed the engine since.
			throw new IllegalArgumentException(
					"Only the latest run can be resumed; run " + runs.getLast() + " came after " + resumeRun + ".");
		}
		final MigrationPipelineReport earlier;
		try {
			earlier = new JsonConverter().fromJsonString(
					Files.readString(workspaceDirectory.toPath().resolve(resumeRun).resolve("pipeline-report.json")),
					MigrationPipelineReport.class);
		} catch (IOException | RuntimeException e) {
			throw new IllegalArgumentException("The report of run " + resumeRun + " cannot be read.", e);
		}
		if (earlier.status() != Status.FAILED) {
			throw new IllegalArgumentException(
					"Run " + resumeRun + " is " + earlier.status() + "; only a failed run can be resumed.");
		}
		if (!engineIdentity.equals(earlier.engineIdentity())) {
			throw new IllegalArgumentException("Run " + resumeRun + " used another engine.");
		}
		final var carried = new java.util.EnumMap<Step, StepReport>(Step.class);
		carriedLoadJobs = List.of();
		final StepReport load = earlier.step(Step.LOAD);
		if (inputs.loads().size() > 1) {
			// The leading load jobs that succeeded unchanged; the rest run again.
			final var jobs = new ArrayList<JobReport>();
			for (int i = 0; load.jobs() != null && i < inputs.loads().size() && i < load.jobs().size(); i++) {
				final JobReport job = load.jobs().get(i);
				if (!inputs.loadName(i).equals(job.file()) || job.status() != Status.SUCCEEDED
						|| !inputs.loads().get(i).fingerprint().equals(job.inputFingerprint())) {
					break;
				}
				jobs.add(job.carriedFrom(earlier.runId()));
			}
			carriedLoadJobs = List.copyOf(jobs);
			if (jobs.size() < inputs.loads().size()) {
				return carried;
			}
			carried.put(Step.LOAD, load.carriedFrom(earlier.runId()));
		} else if (!inputs.loads().isEmpty()) {
			if (load.status() != Status.SUCCEEDED || load.jobs() != null
					|| !inputs.loadFingerprint().equals(load.inputFingerprint())) {
				return carried;
			}
			carried.put(Step.LOAD, load.carriedFrom(earlier.runId()));
		} else if (load.status() != Status.SKIPPED) {
			return carried;
		}
		final StepReport models = earlier.step(Step.MODELS);
		final StepReport tests = earlier.step(Step.DATA_TESTS);
		if (models.status() == Status.SUCCEEDED && inputs.modelsFingerprint().equals(models.inputFingerprint())
				&& (tests.status() == Status.SUCCEEDED
						|| inputs.models().dataTests().isEmpty() && tests.status() == Status.SKIPPED)) {
			carried.put(Step.MODELS, models.carriedFrom(earlier.runId()));
			if (tests.status() == Status.SUCCEEDED) {
				carried.put(Step.DATA_TESTS, tests.carriedFrom(earlier.runId()));
			}
		} else if (models.status() == Status.FAILED && inputs.modelsFingerprint().equals(models.inputFingerprint())) {
			carryUncertainCommit(earlier, models, carried);
		}
		return carried;
	}

	private void reviewModelRebuilds(final Inputs inputs) {
		if (getDataSource() == null) {
			info("Migration pipeline rebuildStructure is set; give the engine dataSource to review the rebuilds.");
			return;
		}
		try (var connection = getDataSource().getConnection()) {
			modelRebuildReview = MigrationModelRunner.review(connection, inputs.models().plan().models(),
					new com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings(replacement, lockTimeout, true));
		} catch (java.sql.SQLException e) {
			throw new CommandException(
					"Model rebuild review failed (" + e.getClass().getName() + ", SQLSTATE " + e.getSQLState() + ").",
					e);
		}
		info("Migration pipeline structural rebuilds known before the run: ", modelRebuildReview.size());
		for (final String line : modelRebuildReview) {
			info("  ", line);
		}
	}

	/** Load review lines of {@link #previewLoad}, for tests and callers. */
	@Setter(AccessLevel.NONE)
	private List<String> loadPreview = List.of();

	private void previewLoad(final Inputs inputs) {
		if (inputs.loads().isEmpty()) {
			loadPreview = List.of();
			return;
		}
		if (workspaceDirectory == null || getDataSource() == null || sourceDataSource == null) {
			throw new IllegalArgumentException(
					"previewLoad requires workspaceDirectory, sourceDataSource and the engine dataSource.");
		}
		final var lines = new ArrayList<String>();
		final Path previews = workspaceDirectory.toPath().resolve("previews")
				.resolve(RUN_ID.format(Instant.now()) + "-" + UUID.randomUUID().toString().substring(0, 8));
		try {
			for (int i = 0; i < inputs.loads().size(); i++) {
				final TransferDatabaseCommand command = new TransferDatabaseCommand();
				command.setConfigurationFile(inputs.loads().get(i).file().toFile());
				command.setWorkspaceDirectory(previews.resolve("load-" + (i + 1)).toFile());
				command.setExpectedConfigurationFingerprint(inputs.loads().get(i).fingerprint());
				command.setAllowExecution(false);
				command.setSourceDataSource(sourceDataSource);
				command.setDataSource(getDataSource());
				command.setCloseDataSource(false);
				command.run();
				for (final String warning : command.getReview().prepared().warnings()) {
					lines.add(inputs.loadName(i) + ": " + warning);
				}
			}
			if (inputs.loads().size() > 1) {
				for (final String warning : crossJobReferences(inputs)) {
					lines.add("WARNING: " + warning);
				}
			}
		} catch (java.sql.SQLException e) {
			throw new CommandException("Load preview failed: " + e.getMessage(), e);
		}
		loadPreview = List.copyOf(lines);
		info("Migration pipeline load preview (no rows copied): ", previews);
		for (final String line : lines) {
			info(line);
		}
	}

	/** Load jobs that a resumed run carries over; set by {@link #carriedSteps}. */
	private List<JobReport> carriedLoadJobs = List.of();

	/**
	 * The LOAD step before the run, with a report per job when there are several.
	 */
	private StepReport loadReport(final Inputs inputs) {
		if (inputs.loads().isEmpty()) {
			return StepReport.of(Step.LOAD, Status.SKIPPED);
		}
		if (inputs.loads().size() == 1) {
			return StepReport.of(Step.LOAD, Status.NOT_RUN);
		}
		final var jobs = new ArrayList<JobReport>(carriedLoadJobs);
		for (int i = jobs.size(); i < inputs.loads().size(); i++) {
			jobs.add(new JobReport(inputs.loadName(i), Status.NOT_RUN, null, null, null, null, null, null, null, null));
		}
		return StepReport.of(Step.LOAD, Status.NOT_RUN).withJobs(jobs);
	}

	/**
	 * Runs the load jobs in order, each a transfer of its own; the jobs that a
	 * resumed run carried over are skipped. The first failure stops the step.
	 */
	private Outcome loadJobs(final Inputs inputs) throws Exception {
		final var notes = new ArrayList<String>();
		// Jobs read independently; a nontransactional source has no shared snapshot.
		final List<String> warnings = crossJobReferences(inputs);
		for (final String warning : warnings) {
			info("WARNING: ", warning);
		}
		final String warned = warnings.isEmpty() ? "" : ", warnings: " + String.join("; ", warnings);
		stepNote = warnings.isEmpty() ? null : "warnings: " + String.join("; ", warnings);
		int ran = 0;
		for (int i = 0; i < inputs.loads().size(); i++) {
			if (job(i).status() == Status.SUCCEEDED && job(i).carriedFrom() != null) {
				continue;
			}
			final var load = inputs.loads().get(i);
			final Instant started = Instant.now();
			final long start = System.nanoTime();
			updateJob(i, new JobReport(inputs.loadName(i), Status.RUNNING, started.toString(), null, load.fingerprint(),
					null, null, null, null, null));
			info("Migration pipeline load job ", inputs.loadName(i), " started");
			try {
				final String note = releaseRetainedStage(Step.LOAD, inputs.loadName(i), getDataSource());
				final Outcome outcome = transfer(load.file(), load.fingerprint(), sourceDataSource, getDataSource(),
						runDirectory.resolve("load-" + (i + 1)));
				updateJob(i,
						new JobReport(inputs.loadName(i), Status.SUCCEEDED, started.toString(), elapsed(start),
								load.fingerprint(), outcome.reviewFile(), outcome.resultFile(),
								note == null ? outcome.detail() : outcome.detail() + ", " + note, null, null));
				if (note != null) {
					notes.add(note);
				}
				ran++;
			} catch (final Exception e) {
				final String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
				updateJob(i, new JobReport(inputs.loadName(i), Status.FAILED, started.toString(), elapsed(start),
						load.fingerprint(), failedFile(e, true), failedFile(e, false), null, message, null));
				throw new IllegalStateException("Load job " + inputs.loadName(i) + " failed: " + message, e);
			}
		}
		return new Outcome(null, null, "load jobs run: " + ran + " of " + inputs.loads().size()
				+ (notes.isEmpty() ? "" : ", " + String.join(", ", notes)) + warned);
	}

	/**
	 * Foreign keys of the source that reference a table of another load job. Jobs
	 * read the source at different times, so such rows can reference rows that the
	 * engine does not hold: keep related tables in one job.
	 */
	private List<String> crossJobReferences(final Inputs inputs) throws java.sql.SQLException {
		final var jobByTable = new java.util.HashMap<String, Integer>();
		final var tables = new ArrayList<String[]>();
		try (var connection = sourceDataSource.getConnection()) {
			final var metadata = connection.getMetaData();
			for (int i = 0; i < inputs.loads().size(); i++) {
				final var job = inputs.loads().get(i).configuration();
				for (final String table : job.tables()) {
					final int dot = table.lastIndexOf('.');
					final String[] found = sourceTable(metadata, connection.getCatalog(),
							dot < 0 ? job.sourceSchema() : table.substring(0, dot),
							dot < 0 ? table : table.substring(dot + 1));
					if (found == null) {
						continue;
					}
					jobByTable.put(key(found[0], found[1]), i);
					tables.add(new String[] { found[0], found[1], String.valueOf(i) });
				}
			}
			final var warnings = new java.util.LinkedHashSet<String>();
			for (final String[] table : tables) {
				final int job = Integer.parseInt(table[2]);
				try (var keys = metadata.getImportedKeys(connection.getCatalog(), table[0], table[1])) {
					while (keys.next()) {
						final Integer other = jobByTable
								.get(key(keys.getString("PKTABLE_SCHEM"), keys.getString("PKTABLE_NAME")));
						if (other != null && other != job) {
							warnings.add(table[1] + " (" + inputs.loadName(job) + ") references "
									+ keys.getString("PKTABLE_NAME") + " (" + inputs.loadName(other)
									+ "); the jobs read the source at different times, so the engine can hold rows"
									+ " whose referenced row it lacks. Load related tables in one job.");
						}
					}
				}
			}
			return List.copyOf(warnings);
		}
	}

	private static String[] sourceTable(final java.sql.DatabaseMetaData metadata, final String catalog,
			final String schema, final String table) throws java.sql.SQLException {
		for (final String name : new java.util.LinkedHashSet<>(
				List.of(table, table.toUpperCase(Locale.ROOT), table.toLowerCase(Locale.ROOT)))) {
			try (var found = metadata.getTables(catalog, schema, name, null)) {
				while (found.next()) {
					if (name.equals(found.getString("TABLE_NAME"))) {
						return new String[] { found.getString("TABLE_SCHEM"), name };
					}
				}
			}
		}
		return null;
	}

	private static String key(final String schema, final String table) {
		return (schema == null ? "" : schema.toUpperCase(Locale.ROOT)) + "." + table.toUpperCase(Locale.ROOT);
	}

	private JobReport job(final int index) {
		return report.step(Step.LOAD).jobs().get(index);
	}

	private void updateJob(final int index, final JobReport job) {
		final StepReport load = report.step(Step.LOAD);
		final var jobs = new ArrayList<>(load.jobs());
		jobs.set(index, job);
		update(load.withJobs(jobs), report.status());
	}

	/** Result of a step for the report. */
	private record Outcome(String reviewFile, String resultFile, String detail) {
	}

	@FunctionalInterface
	private interface StepAction {
		Outcome run() throws Exception;
	}

	private void step(final Step step, final String fingerprint, final StepAction action) {
		final Instant started = Instant.now();
		final long start = System.nanoTime();
		update(new StepReport(step, Status.RUNNING, started.toString(), null, fingerprint, null, null, null, null),
				Status.RUNNING);
		info("Migration pipeline step ", step, " started");
		try {
			final Outcome outcome = action.run();
			stepNote = null;
			update(new StepReport(step, Status.SUCCEEDED, started.toString(), elapsed(start), fingerprint,
					outcome.reviewFile(), outcome.resultFile(), outcome.detail(), null), Status.RUNNING);
			info("Migration pipeline step ", step, " succeeded",
					outcome.detail() == null ? "" : ": " + outcome.detail());
		} catch (final DataTestsFailed e) {
			stepNote = null;
			update(new StepReport(step, Status.FAILED, started.toString(), elapsed(start), fingerprint, null,
					modelResultFile(),
					e.transactional ? null : "Published models remain available; no run-wide rollback.",
					e.transactional ? "Rolled back: data tests failed."
							: "Data tests failed; published models remain."),
					Status.RUNNING);
			update(new StepReport(Step.DATA_TESTS, Status.FAILED, started.toString(), elapsed(start), fingerprint, null,
					null, e.summary, e.getMessage()), Status.FAILED);
			throw new CommandException("Migration pipeline stopped at " + Step.DATA_TESTS + ": " + e.getMessage()
					+ " Report: " + reportFile, e);
		} catch (final Exception e) {
			final String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			final StepReport failed = new StepReport(step, Status.FAILED, started.toString(), elapsed(start),
					fingerprint, failedFile(e, true), step == Step.MODELS ? modelResultFile() : failedFile(e, false),
					stepNote, message);
			stepNote = null;
			update(failed, Status.FAILED);
			throw new CommandException(
					"Migration pipeline stopped at " + step + ": " + message + " Report: " + reportFile, e);
		}
	}

	/**
	 * Transfer reports of a failed transfer step, kept by the command that failed.
	 */
	private String failedFile(final Exception e, final boolean review) {
		return e instanceof TransferStepException failure ? (review ? failure.reviewFile : failure.resultFile) : null;
	}

	private static Long elapsed(final long start) {
		return (System.nanoTime() - start) / 1_000_000L;
	}

	private void update(final StepReport step, final Status overall) {
		final StepReport current = report.step(step.step());
		// A step update keeps the job reports that the step wrote.
		report = report.with(step.jobs() == null && current.jobs() != null ? step.withJobs(current.jobs()) : step,
				overall);
		try {
			report.write(reportFile);
		} catch (IOException e) {
			throw new CommandException("Migration pipeline report cannot be written: " + reportFile, e);
		}
	}

	private void finish(final Status status) {
		report = new MigrationPipelineReport(report.formatVersion(), report.runId(), report.pipelineFingerprint(),
				status, report.steps(), report.engineIdentity(), report.resumedFrom());
		try {
			report.write(reportFile);
		} catch (IOException e) {
			throw new CommandException("Migration pipeline report cannot be written: " + reportFile, e);
		}
	}

	private Outcome models(final Inputs inputs) throws IOException {
		requireUnchanged(inputs);
		final ExecuteMigrationModelsCommand command = new ExecuteMigrationModelsCommand();
		command.setConfigurationFile(inputs.pipeline().models().toFile());
		command.setDataSource(getDataSource());
		command.setCloseDataSource(false);
		command.setUnitTestsEnabled(true);
		command.setDataTestsEnabled(true);
		command.setFullRefresh(fullRefresh);
		command.setStrictReferences(strictReferences);
		command.setReplacement(replacement);
		command.setLockTimeout(lockTimeout);
		command.setRebuildStructure(rebuildStructure);
		command.setStepClasspath(stepClasspath);
		try {
			command.run();
		} catch (final RuntimeException e) {
			try {
				writeModelResult(command);
				writeUncertainCommit(command);
			} catch (IOException auditFailure) {
				e.addSuppressed(auditFailure);
			}
			final var results = command.getDataTestResults();
			if (command.getResult() != null && command.getResult().failures().isEmpty() && results != null
					&& !results.isSuccess()) {
				throw new DataTestsFailed(results, command.getResult().transactional());
			}
			throw e;
		}
		writeModelResult(command);
		// The publish step uses the declarations of the built models only.
		requireUnchanged(inputs);
		final var results = command.getDataTestResults();
		if (results != null && !results.tests().isEmpty()) {
			update(new StepReport(Step.DATA_TESTS, Status.SUCCEEDED, Instant.now().toString(), null,
					inputs.modelsFingerprint(), null, null, results.summary(), null), Status.RUNNING);
		}
		return new Outcome(null, modelResultFile(), "unit tests passed: " + command.getUnitTestResults().size()
				+ ", models built: " + command.getResult().models().size() + (fullRefresh ? ", fullRefresh" : "")
				+ (command.getResult().transactional() ? "" : ", per-model publication; no run-wide rollback")
				+ (command.getWarnings().isEmpty() ? "" : ", warnings: " + String.join("; ", command.getWarnings())));
	}

	private void writeModelResult(ExecuteMigrationModelsCommand command) throws IOException {
		if (command.getResult() == null)
			return;
		if (!command.getResult().transactional())
			stepNote = "per-model publication; published: " + command.getResult().models().stream()
					.filter(model -> model
							.status() == com.sqlapp.data.db.command.migration.model.MigrationModelRunner.Status.SUCCESS)
					.count() + "; published outputs remain on failure; inspect uncertain DDL before retry";
		final String json = new JsonConverter()
				.toJsonString(java.util.Map.of("formatVersion", 1, "result", command.getResult()));
		com.sqlapp.data.db.command.migration.internal.AtomicMigrationFile.write(
				runDirectory.resolve("models-result.json"),
				file -> Files.writeString(file, json, java.nio.charset.StandardCharsets.UTF_8));
	}

	/**
	 * What a resumed run needs to look up a MODELS commit whose acknowledgement was
	 * lost. It is written only for a commit sent after every model was built and
	 * every ERROR data test passed.
	 *
	 * @param runId             model run ID
	 * @param attemptId         transaction attempt ID
	 * @param product           database product
	 * @param serverVersion     server version
	 * @param transactionId     top-level transaction ID
	 * @param transactionIdType SQL type of the ID
	 * @param models            number of built models
	 * @param dataTests         data test summary, or null when none ran
	 */
	record UncertainModelCommit(String runId, String attemptId, String product, String serverVersion,
			String transactionId, String transactionIdType, int models, String dataTests) {
		MigrationModelTransactionEvidence evidence() {
			return new MigrationModelTransactionEvidence(product, serverVersion, transactionId, transactionIdType, null,
					null, 0);
		}
	}

	/** Versioned file of {@link UncertainModelCommit}. */
	record UncertainModelCommitFile(int formatVersion, UncertainModelCommit uncertainCommit) {
	}

	private static final String UNCERTAIN_COMMIT_FILE = "models-uncertain-commit.json";

	private void writeUncertainCommit(final ExecuteMigrationModelsCommand command) throws IOException {
		final var attempt = command.getUncertainCommit();
		if (attempt == null || attempt.evidence() == null || attempt.evidence().transactionId() == null)
			return;
		final var evidence = attempt.evidence();
		final var commit = new UncertainModelCommit(attempt.runId(), attempt.attemptId(), evidence.product(),
				evidence.serverVersion(), evidence.transactionId(), evidence.transactionIdType(),
				attempt.models().size(), attempt.dataTests() == null ? null : attempt.dataTests().summary());
		final String json = new JsonConverter().toJsonString(new UncertainModelCommitFile(1, commit));
		com.sqlapp.data.db.command.migration.internal.AtomicMigrationFile.write(
				runDirectory.resolve(UNCERTAIN_COMMIT_FILE),
				file -> Files.writeString(file, json, java.nio.charset.StandardCharsets.UTF_8));
		stepNote = "commit not acknowledged: transaction " + evidence.transactionId() + " ("
				+ evidence.transactionIdType() + "); resuming this run looks up its outcome";
	}

	/**
	 * MODELS and DATA_TESTS of a run whose MODELS commit was not acknowledged,
	 * carried over only when the transaction is found committed. An aborted
	 * transaction lets the resumed run build the models again; any other answer
	 * stops the resume.
	 */
	private void carryUncertainCommit(final MigrationPipelineReport earlier, final StepReport models,
			final java.util.Map<Step, StepReport> carried) {
		final Path file = workspaceDirectory.toPath().resolve(earlier.runId()).resolve(UNCERTAIN_COMMIT_FILE);
		if (!Files.isRegularFile(file))
			return;
		final UncertainModelCommit commit;
		try {
			final var read = new JsonConverter().fromJsonString(Files.readString(file), UncertainModelCommitFile.class);
			if (read.formatVersion() != 1 || read.uncertainCommit() == null)
				throw new IllegalArgumentException("unsupported format");
			commit = read.uncertainCommit();
		} catch (IOException | RuntimeException e) {
			throw new IllegalArgumentException("The uncertain commit record of run " + earlier.runId()
					+ " cannot be read, so its MODELS outcome is unknown: " + file, e);
		}
		final String manual = "Look up transaction " + commit.transactionId() + " (" + commit.transactionIdType()
				+ ") on a new connection to the same primary and database with "
				+ ("xid8".equals(commit.transactionIdType()) ? "pg_xact_status(id::xid8)" : "txid_status(id::bigint)")
				+ "; if it committed or aborted, resume again, otherwise investigate before running again.";
		String status;
		try (var connection = getDataSource().getConnection()) {
			final var executor = com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver.resolve(connection);
			status = executor.transactionStatus(connection, commit.evidence());
		} catch (java.sql.SQLException | RuntimeException e) {
			throw new IllegalArgumentException("The outcome of the MODELS commit of run " + earlier.runId()
					+ " cannot be looked up (" + e.getClass().getSimpleName()
					+ (e instanceof java.sql.SQLException sql ? ", SQLSTATE " + sql.getSQLState() : "") + "). "
					+ manual, e);
		}
		if ("aborted".equals(status)) {
			info("Migration pipeline: the MODELS transaction ", commit.transactionId(), " of run ", earlier.runId(),
					" was aborted; the models are built again");
			return;
		}
		if (!"committed".equals(status)) {
			throw new IllegalArgumentException("The MODELS commit of run " + earlier.runId() + " is "
					+ (status == null ? "no longer known to the server" : status) + ", so it cannot be resumed. "
					+ manual);
		}
		final String note = "commit confirmed after the acknowledgement was lost (transaction " + commit.transactionId()
				+ "); outputs are not checked for later external changes";
		carried.put(Step.MODELS,
				new StepReport(Step.MODELS, Status.SUCCEEDED, models.startedAt(), models.elapsedMillis(),
						models.inputFingerprint(), null, file.toString(),
						"models built: " + commit.models() + ", " + note, null, earlier.runId()));
		if (commit.dataTests() != null) {
			carried.put(Step.DATA_TESTS, new StepReport(Step.DATA_TESTS, Status.SUCCEEDED, models.startedAt(), null,
					models.inputFingerprint(), null, null, commit.dataTests(), null, earlier.runId()));
		}
		info("Migration pipeline: the MODELS transaction ", commit.transactionId(), " of run ", earlier.runId(),
				" committed; MODELS is carried over");
	}

	private String modelResultFile() {
		final Path file = runDirectory.resolve("models-result.json");
		return Files.isRegularFile(file) ? file.toString() : null;
	}

	/**
	 * Data tests failed; transaction mode determines whether publications remain.
	 */
	private static final class DataTestsFailed extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final String summary;
		private final boolean transactional;

		DataTestsFailed(final MigrationModelDataTests.Results results, boolean transactional) {
			super("Data tests failed (" + results.summary() + "): " + results.tests().stream()
					.filter(test -> test.status() != MigrationModelDataTests.Status.PASS
							&& test.status() != MigrationModelDataTests.Status.WARN)
					.map(test -> test.id() + ": " + test.message()).collect(java.util.stream.Collectors.joining("; ")));
			this.summary = results.summary();
			this.transactional = transactional;
		}
	}

	private void requireUnchanged(final Inputs inputs) throws IOException {
		final var models = resolveModels(inputs.pipeline().models());
		if (!modelsFingerprint(inputs.pipeline().models(), models).equals(inputs.modelsFingerprint())) {
			throw new IllegalStateException("Model definitions changed during the run. Review the pipeline again.");
		}
	}

	private Outcome publish(final Inputs inputs) throws Exception {
		final var io = new TransferJobConfigurationIO();
		final var current = io.read(inputs.publish().file());
		if (!current.fingerprint().equals(inputs.publish().fingerprint())) {
			throw new IllegalStateException("The publish job changed during the run. Review the pipeline again.");
		}
		final var job = current.configuration();
		final String engineSchema;
		try (var connection = getDataSource().getConnection()) {
			engineSchema = com.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect(connection)
					.getCatalogReader().getSchemaReader().getCurrentSchemaName(connection);
		}
		final var mapping = contract(inputs, job, engineSchema);
		final Path directory = Files.createDirectories(runDirectory.resolve("publish-job"));
		String mappingFile = null;
		if (!mapping.tables().isEmpty()) {
			final var mappingIO = new TransferNameMappingIO();
			mappingIO.write(directory.resolve("model-types.yaml"), mappingIO.format(mapping), null);
			mappingFile = "model-types.yaml";
		}
		final var derived = new TransferJobConfiguration(job.formatVersion(), job.source(), job.target(), job.tables(),
				job.schemaMode(), job.sourceSchema(), job.targetSchema(), mappingFile, job.chunkSize(), job.verify(),
				job.dataMode(), job.files(), job.compatibilityPolicy(), job.allowDestructiveSchemaChanges(),
				job.generatedKeyColumn(), job.insertMethod(), job.targetPreparation(), job.generatedKeyCounters(),
				job.defaultConversion(), job.createForeignKeys(), job.incremental());
		final var written = io.write(directory.resolve("publish.yaml"), io.format(derived), null);
		stepNote = releaseRetainedStage(Step.PUBLISH, null, targetDataSource);
		final Outcome outcome = transfer(written.file(), written.fingerprint(), getDataSource(), targetDataSource,
				runDirectory.resolve("publish"));
		return new Outcome(outcome.reviewFile(), outcome.resultFile(),
				stepNote == null ? outcome.detail() : outcome.detail() + ", " + stepNote);
	}

	/**
	 * Drops the staging tables that the latest earlier failed transfer of a step
	 * (LOAD or PUBLISH) retained, when its staged replacement settled. Runs are
	 * read newest first; a run whose step succeeded ends the search, since a
	 * successful replacement drops its stages. An unconfirmed commit or rollback
	 * stops the run.
	 *
	 * @param stepName  the transfer step
	 * @param stageData the database of its stages
	 * @return a note for the report, or null when nothing was dropped
	 */
	private String releaseRetainedStage(final Step stepName, final String jobName, final DataSource stageData)
			throws IOException {
		final List<Path> runs;
		try (var stream = Files.list(workspaceDirectory.toPath())) {
			runs = stream.filter(Files::isDirectory).filter(run -> !run.equals(runDirectory))
					.sorted(java.util.Comparator.comparing(Path::getFileName).reversed()).toList();
		}
		for (final Path run : runs) {
			final Path file = run.resolve("pipeline-report.json");
			if (!Files.isRegularFile(file)) {
				continue;
			}
			final MigrationPipelineReport earlier;
			try {
				earlier = new JsonConverter().fromJsonString(Files.readString(file), MigrationPipelineReport.class);
			} catch (RuntimeException e) {
				continue;
			}
			final StepReport recorded = earlier.step(stepName);
			// The same load job of an earlier run with several, or the whole step.
			final JobReport job = jobName == null || recorded.jobs() == null ? null
					: recorded.jobs().stream().filter(value -> jobName.equals(value.file())).findFirst().orElse(null);
			if (jobName != null && recorded.jobs() != null && job == null) {
				continue;
			}
			final Status status = job == null ? recorded.status() : job.status();
			final String resultFile = job == null ? recorded.resultFile() : job.resultFile();
			if (status == Status.SUCCEEDED) {
				return null;
			}
			if (status != Status.FAILED || resultFile == null || !Files.isRegularFile(Path.of(resultFile))) {
				continue;
			}
			final var saved = new JsonConverter().fromJsonString(Files.readString(Path.of(resultFile)),
					java.util.Map.class);
			if (!(saved.get("outcome") instanceof java.util.Map<?, ?> outcome))
				throw new IllegalStateException("The failed transfer result is invalid: " + resultFile);
			// An ordinary initial copy has no retained replacement stage to release.
			// Its partial input rows are never deleted automatically.
			if (outcome.get("staging") == null)
				continue;
			final TransferStagedReplacement.Release release;
			try {
				release = TransferStagedReplacement.releaseSettledStage(Path.of(resultFile), stageData);
			} catch (RuntimeException e) {
				throw new IllegalStateException("The failed " + stepName + " of run " + earlier.runId()
						+ " retained staging tables that cannot be released: " + e.getMessage()
						+ " Compare them with its transfer result, then drop them before running again.", e);
			}
			if (release.droppedStages().isEmpty()) {
				return null;
			}
			final String note = "released staging of run " + earlier.runId() + " (" + release.state() + "): "
					+ String.join(", ", release.droppedStages());
			info("Migration pipeline ", note);
			return note;
		}
		return null;
	}

	/** Contract mapping of the published model tables with declared columns. */
	private static TransferNameMappingIO.Configuration contract(final Inputs inputs, final TransferJobConfiguration job,
			String engineSchema) {
		final var all = MigrationModelTargetMapping.of(inputs.models().plan());
		final var selected = new LinkedHashMap<String, TransferNameMappingIO.TableMapping>();
		String sourceSchema = job.sourceSchema() == null ? engineSchema : job.sourceSchema();
		for (var model : inputs.models().plan().models()) {
			if (!model.hasDeclaredColumns())
				continue;
			String schema = model.schemaName() == null ? engineSchema : model.schemaName();
			if (schema == null)
				throw new IllegalArgumentException(
						"Cannot resolve the engine schema for model contracts; specify model schema and publish sourceSchema.");
			String name = model.schemaName() == null ? model.name() : model.schemaName() + "." + model.name();
			String qualified = (schema + "." + model.name()).toUpperCase(Locale.ROOT);
			if (job.tables().stream().map(value -> value.toUpperCase(Locale.ROOT))
					.anyMatch(value -> value.equals(qualified) || value.endsWith("." + qualified)
							|| value.equals(model.name().toUpperCase(Locale.ROOT))
									&& schema.equalsIgnoreCase(sourceSchema)))
				selected.put(name, all.tables().get(name));
		}
		return new TransferNameMappingIO.Configuration(1, selected);
	}

	private Outcome transfer(final Path job, final String fingerprint, final DataSource from, final DataSource to,
			final Path workspace) throws Exception {
		final TransferDatabaseCommand command = new TransferDatabaseCommand();
		command.setConfigurationFile(job.toFile());
		command.setWorkspaceDirectory(workspace.toFile());
		command.setExpectedConfigurationFingerprint(fingerprint);
		command.setAllowExecution(true);
		command.setSourceDataSource(from);
		command.setDataSource(to);
		command.setCloseDataSource(false);
		try {
			command.run();
		} catch (RuntimeException e) {
			throw new TransferStepException(e, path(command.getReviewFile()), path(command.getResultFile()));
		}
		final var result = command.getResult();
		final List<String> detail = new ArrayList<>();
		detail.add("phase: " + result.phase());
		if (result.verificationResult() != null) {
			detail.add("verified: " + result.verificationResult().isMatch());
		}
		return new Outcome(path(command.getReviewFile()), path(command.getResultFile()), String.join(", ", detail));
	}

	private static String path(final Path path) {
		return path == null ? null : path.toAbsolutePath().toString();
	}

	/** A failed transfer with the reports it left. */
	private static final class TransferStepException extends Exception {
		private static final long serialVersionUID = 1L;
		private final String reviewFile;
		private final String resultFile;

		TransferStepException(final RuntimeException cause, final String reviewFile, final String resultFile) {
			super(cause.getMessage(), cause);
			this.reviewFile = reviewFile;
			this.resultFile = resultFile;
		}
	}

	private static void close(final DataSource dataSource) {
		if (dataSource instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			} catch (Exception ignored) {
				// Closing a pool must not hide the outcome of the run.
			}
		}
	}
}
