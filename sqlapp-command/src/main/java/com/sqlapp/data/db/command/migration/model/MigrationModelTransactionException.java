/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.model;

import java.sql.SQLException;

import com.sqlapp.jdbc.bulk.MigrationModelTransactionEvidence;

/**
 * The outcome of a model run transaction is not known: the run must not be
 * retried, its state file must not be written and nothing may be published
 * until an operator has looked it up. The message carries no row values.
 */
public class MigrationModelTransactionException extends SQLException {
	private static final long serialVersionUID = 1L;

	public enum Outcome {
		/**
		 * The commit was sent but not acknowledged. A later rollback, whether it
		 * succeeds or not, does not show that the commit failed.
		 */
		COMMIT_UNCERTAIN,
		/**
		 * The run failed and its rollback was not acknowledged; the connection was left
		 * as it was, without restoring auto-commit, which could commit.
		 */
		ROLLBACK_UNCONFIRMED
	}

	private final Outcome outcome;
	private final String runId;
	private final String attemptId;
	private final transient MigrationModelTransactionEvidence evidence;

	public MigrationModelTransactionException(final Outcome outcome, final String runId, final String attemptId,
			final MigrationModelTransactionEvidence evidence, final Throwable cause) {
		super(message(outcome, runId, attemptId, evidence), cause);
		this.outcome = outcome;
		this.runId = runId;
		this.attemptId = attemptId;
		this.evidence = evidence;
	}

	private static String message(final Outcome outcome, final String runId, final String attemptId,
			final MigrationModelTransactionEvidence evidence) {
		final StringBuilder message = new StringBuilder("Migration model run ").append(runId).append(" attempt ")
				.append(attemptId).append(": ")
				.append(outcome == Outcome.COMMIT_UNCERTAIN
						? "the commit was not acknowledged, so the models may or may not be committed."
						: "the rollback was not acknowledged, so the outcome of the run is not known.");
		if (evidence != null && evidence.transactionId() != null) {
			message.append(" Transaction ").append(evidence.transactionId()).append(" (")
					.append(evidence.transactionIdType()).append(") on ").append(evidence.product()).append(' ')
					.append(evidence.serverVersion()).append('.');
			if (evidence.statusQuery() != null) {
				message.append(" Look it up on a new connection to the same primary and database: ")
						.append(evidence.statusQuery())
						.append(" (committed, aborted, in progress; NULL means the status is no longer kept).");
			}
		}
		return message.append(" Do not retry, publish or update the state file until the outcome is confirmed.")
				.toString();
	}

	public Outcome outcome() {
		return outcome;
	}

	public String runId() {
		return runId;
	}

	public String attemptId() {
		return attemptId;
	}

	/** Evidence captured before the commit, or null when none was captured. */
	public MigrationModelTransactionEvidence evidence() {
		return evidence;
	}
}
