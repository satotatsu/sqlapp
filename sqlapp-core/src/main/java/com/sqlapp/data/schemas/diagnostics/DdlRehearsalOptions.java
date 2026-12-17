/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Objects;

import javax.sql.DataSource;

import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.schemas.EqualsHandler;

/**
 * Options of a DDL rehearsal.
 *
 * @param dataSource              the disposable rehearsal database; never a
 *                                shared or production database
 * @param statements              statements to rehearse, or {@code null} to
 *                                rehearse the generated diff SQL
 * @param driftPolicy             policy of the comparison after the migration
 * @param equalsHandler           handler of the generated diff, or {@code null}
 *                                for the default
 * @param keepObjects             whether to keep the created objects for
 *                                inspection
 * @param failOnIndeterminate     whether an indeterminate rehearsal fails the
 *                                policy
 * @param statementTimeoutSeconds timeout of each statement, or {@code null}
 */
public record DdlRehearsalOptions(DataSource dataSource, List<RehearsalStatement> statements,
		DiagnosticPolicy driftPolicy, EqualsHandler equalsHandler, boolean keepObjects, boolean failOnIndeterminate,
		Integer statementTimeoutSeconds) {

	public DdlRehearsalOptions {
		Objects.requireNonNull(dataSource, "dataSource");
		statements = statements == null ? null : List.copyOf(statements);
		Objects.requireNonNull(driftPolicy, "driftPolicy");
		if (statementTimeoutSeconds != null && statementTimeoutSeconds <= 0) {
			throw new IllegalArgumentException("statementTimeoutSeconds must be positive: " + statementTimeoutSeconds);
		}
	}

	/** Rehearses the generated diff SQL with the default policy and cleanup. */
	public static DdlRehearsalOptions of(final DataSource dataSource) {
		return new DdlRehearsalOptions(dataSource, null, DiagnosticPolicy.DEFAULT, null, false, false, null);
	}

	public DdlRehearsalOptions withStatements(final List<RehearsalStatement> value) {
		return new DdlRehearsalOptions(dataSource, value, driftPolicy, equalsHandler, keepObjects, failOnIndeterminate,
				statementTimeoutSeconds);
	}

	public DdlRehearsalOptions withDriftPolicy(final DiagnosticPolicy value) {
		return new DdlRehearsalOptions(dataSource, statements, value, equalsHandler, keepObjects, failOnIndeterminate,
				statementTimeoutSeconds);
	}

	public DdlRehearsalOptions withEqualsHandler(final EqualsHandler value) {
		return new DdlRehearsalOptions(dataSource, statements, driftPolicy, value, keepObjects, failOnIndeterminate,
				statementTimeoutSeconds);
	}

	public DdlRehearsalOptions withKeepObjects(final boolean value) {
		return new DdlRehearsalOptions(dataSource, statements, driftPolicy, equalsHandler, value, failOnIndeterminate,
				statementTimeoutSeconds);
	}

	public DdlRehearsalOptions withFailOnIndeterminate(final boolean value) {
		return new DdlRehearsalOptions(dataSource, statements, driftPolicy, equalsHandler, keepObjects, value,
				statementTimeoutSeconds);
	}

	public DdlRehearsalOptions withStatementTimeoutSeconds(final Integer value) {
		return new DdlRehearsalOptions(dataSource, statements, driftPolicy, equalsHandler, keepObjects,
				failOnIndeterminate, value);
	}

	/**
	 * One statement to rehearse.
	 *
	 * @param source where it comes from, such as {@code GENERATED} or
	 *               {@code V2__add.sql:12}
	 * @param sql    the statement text
	 */
	public record RehearsalStatement(String source, String sql) {
		public RehearsalStatement {
			Objects.requireNonNull(source, "source");
			Objects.requireNonNull(sql, "sql");
		}
	}
}
