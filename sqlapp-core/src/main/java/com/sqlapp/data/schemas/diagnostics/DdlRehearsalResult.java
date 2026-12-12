/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.diagnostics.EvidenceMethod;
import com.sqlapp.data.schemas.DbCommonObject;

/**
 * Result of a DDL rehearsal.
 *
 * @param status         {@code PASSED}, {@code FAILED} or {@code INDETERMINATE}
 * @param reason         why the status was reached
 * @param database       the connected database and its conditions
 * @param setup          statements that created the schema before the change
 * @param statements     the rehearsed statements
 * @param drift          the comparison after the migration, or {@code null}
 *                       when the migration did not run to the end
 * @param normalized     the schema read back after the migration, or
 *                       {@code null} when it was not read
 * @param createdSchemas schemas that the rehearsal created
 * @param cleanup        what happened to the created objects
 * @param cleanupMessage the failure of the cleanup, or {@code null}
 * @param policyPassed   whether the policy passed
 */
public record DdlRehearsalResult(Status status, String reason, Database database, List<StatementResult> setup,
		List<StatementResult> statements, SchemaDriftResult drift, DbCommonObject<?> normalized,
		List<String> createdSchemas, Cleanup cleanup, String cleanupMessage, boolean policyPassed) {

	public DdlRehearsalResult {
		Objects.requireNonNull(status, "status");
		Objects.requireNonNull(database, "database");
		setup = List.copyOf(setup);
		statements = List.copyOf(statements);
		createdSchemas = List.copyOf(createdSchemas);
		Objects.requireNonNull(cleanup, "cleanup");
	}

	/** Evidence of every result of a rehearsal. */
	public EvidenceMethod evidence() {
		return EvidenceMethod.REHEARSAL;
	}

	/** The first failed statement, or {@code null}. */
	public StatementResult firstFailure() {
		for (final StatementResult statement : statements) {
			if (statement.outcome() == StatementOutcome.FAILED) {
				return statement;
			}
		}
		return null;
	}

	public enum Status {
		PASSED, FAILED, INDETERMINATE
	}

	public enum StatementOutcome {
		SUCCEEDED, FAILED, NOT_RUN
	}

	public enum Cleanup {
		/** Every created object was dropped. */
		DROPPED,
		/** The objects were kept on request. */
		KEPT,
		/** Dropping failed; objects may remain. */
		FAILED
	}

	/**
	 * The connected database.
	 *
	 * @param productName    product name reported by the driver
	 * @param productVersion product version reported by the driver
	 * @param rehearsedAt    start time (ISO-8601)
	 * @param warnings       differences from the Schema model, such as another
	 *                       version
	 */
	public record Database(String productName, String productVersion, String rehearsedAt, List<String> warnings) {
		public Database {
			warnings = List.copyOf(warnings);
		}
	}

	/**
	 * One executed or skipped statement.
	 *
	 * @param index         position, counted from 1
	 * @param source        where the statement comes from
	 * @param sql           the statement text
	 * @param outcome       what happened
	 * @param sqlState      SQLState of a failure, or {@code null}
	 * @param message       message of a failure, or {@code null}
	 * @param elapsedMillis time spent, or {@code null} when not run
	 */
	public record StatementResult(int index, String source, String sql, StatementOutcome outcome, String sqlState,
			String message, Long elapsedMillis) {
	}
}
