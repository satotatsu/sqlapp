/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.pipeline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.sqlapp.data.db.command.migration.internal.AtomicMigrationFile;
import com.sqlapp.util.JsonConverter;

/**
 * Outcome of one pipeline run, rewritten after every step. A failed step names
 * where the run stopped; the following steps are {@link Status#NOT_RUN}. A
 * failed run can be resumed by a new run that carries over the leading steps
 * that succeeded with unchanged definitions; see
 * {@link RunMigrationPipelineCommand#setResumeRun(String)}.
 *
 * @param formatVersion       1
 * @param runId               identifier of the run and name of its directory
 * @param pipelineFingerprint approved fingerprint of the pipeline inputs
 * @param status              overall status
 * @param steps               load, models, data tests and publish, in order
 * @param engineIdentity      connection fingerprint of the engine the run used
 * @param resumedFrom         run that this run resumed, or null
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
public record MigrationPipelineReport(int formatVersion, String runId, String pipelineFingerprint, Status status,
		List<StepReport> steps, String engineIdentity, String resumedFrom) {
	public enum Status {
		NOT_RUN, RUNNING, SUCCEEDED, FAILED, SKIPPED
	}

	public enum Step {
		LOAD, MODELS, DATA_TESTS, PUBLISH
	}

	/**
	 * @param step             step
	 * @param status           status
	 * @param startedAt        ISO-8601 start time
	 * @param elapsedMillis    duration
	 * @param inputFingerprint fingerprint of the definition the step ran
	 * @param reviewFile       transfer review report
	 * @param resultFile       transfer result report or versioned per-model result
	 *                         artifact
	 * @param detail           counts, such as built models and passed unit tests
	 * @param message          failure message
	 * @param carriedFrom      run in which the step ran, when a resumed run carried
	 *                         it over instead of running it
	 * @param jobs             LOAD with more than one load job: each job, in order;
	 *                         null otherwise
	 */
	@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
	public record StepReport(Step step, Status status, String startedAt, Long elapsedMillis, String inputFingerprint,
			String reviewFile, String resultFile, String detail, String message, String carriedFrom,
			List<JobReport> jobs) {
		public StepReport {
			jobs = jobs == null ? null : List.copyOf(jobs);
		}

		public StepReport(final Step step, final Status status, final String startedAt, final Long elapsedMillis,
				final String inputFingerprint, final String reviewFile, final String resultFile, final String detail,
				final String message, final String carriedFrom) {
			this(step, status, startedAt, elapsedMillis, inputFingerprint, reviewFile, resultFile, detail, message,
					carriedFrom, null);
		}

		public StepReport(final Step step, final Status status, final String startedAt, final Long elapsedMillis,
				final String inputFingerprint, final String reviewFile, final String resultFile, final String detail,
				final String message) {
			this(step, status, startedAt, elapsedMillis, inputFingerprint, reviewFile, resultFile, detail, message,
					null, null);
		}

		/** This step as carried over from the run it ran in. */
		StepReport carriedFrom(final String runId) {
			return carriedFrom != null ? this
					: new StepReport(step, status, startedAt, elapsedMillis, inputFingerprint, reviewFile, resultFile,
							detail, message, runId,
							jobs == null ? null : jobs.stream().map(job -> job.carriedFrom(runId)).toList());
		}

		StepReport withJobs(final List<JobReport> value) {
			return new StepReport(step, status, startedAt, elapsedMillis, inputFingerprint, reviewFile, resultFile,
					detail, message, carriedFrom, value);
		}

		static StepReport of(final Step step, final Status status) {
			return new StepReport(step, status, null, null, null, null, null, null, null);
		}
	}

	/**
	 * One load job of a LOAD step with several.
	 *
	 * @param file             the job file, as the pipeline names it
	 * @param status           status
	 * @param startedAt        ISO-8601 start time
	 * @param elapsedMillis    duration
	 * @param inputFingerprint fingerprint of the job
	 * @param reviewFile       transfer review report
	 * @param resultFile       transfer result report
	 * @param detail           transfer counts
	 * @param message          failure message
	 * @param carriedFrom      run in which the job ran, when a resumed run carried
	 *                         it over
	 */
	@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
	public record JobReport(String file, Status status, String startedAt, Long elapsedMillis, String inputFingerprint,
			String reviewFile, String resultFile, String detail, String message, String carriedFrom) {
		JobReport carriedFrom(final String runId) {
			return carriedFrom != null || status != Status.SUCCEEDED ? this
					: new JobReport(file, status, startedAt, elapsedMillis, inputFingerprint, reviewFile, resultFile,
							detail, message, runId);
		}
	}

	public MigrationPipelineReport {
		steps = List.copyOf(steps);
	}

	public StepReport step(final Step step) {
		return steps.stream().filter(value -> value.step() == step).findFirst().orElseThrow();
	}

	MigrationPipelineReport with(final StepReport value, final Status overall) {
		return new MigrationPipelineReport(formatVersion, runId, pipelineFingerprint, overall,
				steps.stream().map(step -> step.step() == value.step() ? value : step).toList(), engineIdentity,
				resumedFrom);
	}

	void write(final Path file) throws IOException {
		final String json = new JsonConverter().toJsonString(this);
		AtomicMigrationFile.write(file, temporary -> Files.writeString(temporary, json, StandardCharsets.UTF_8));
	}
}
