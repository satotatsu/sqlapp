/**
 * Copyright (C) 2007-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package com.sqlapp.jdbc.bulk;

import java.sql.SQLException;
import java.util.Set;

/**
 * Failure messages of model builds and data tests that never quote row values.
 * Messages of sqlapp's own checks name models, columns and counts only and are
 * kept; driver messages are reduced to a category unless the engine knows they
 * describe the SQL only.
 */
public final class MigrationModelFailures {
	/** sqlapp's own validation failures, whose messages carry no row values. */
	private static final Set<Class<? extends RuntimeException>> OWN = Set.of(IllegalArgumentException.class,
			IllegalStateException.class, UnsupportedOperationException.class);

	private MigrationModelFailures() {
	}

	/** Message of a failure for reports and logs. */
	public static String describe(final Exception failure, final MigrationModelExecutor executor) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof SQLException sql) {
				return executor == null ? category(sql, null) : executor.describeFailure(sql);
			}
		}
		if (OWN.contains(failure.getClass()) && failure.getMessage() != null && !failure.getMessage().isBlank()) {
			return failure.getMessage();
		}
		return failure.getClass().getName() + "; run the statement in the engine to see its message";
	}

	/**
	 * Exception type, SQLSTATE and error code, with an optional error kind named by
	 * the engine, such as {@code Conversion Error}.
	 */
	public static String category(final SQLException failure, final String kind) {
		final StringBuilder message = new StringBuilder(kind == null ? "statement failed" : kind).append(" (")
				.append(failure.getClass().getSimpleName());
		if (failure.getSQLState() != null) {
			message.append(", SQLSTATE ").append(failure.getSQLState());
		}
		if (failure.getErrorCode() != 0) {
			message.append(", error code ").append(failure.getErrorCode());
		}
		return message.append("); the database message can contain row values and is not shown."
				+ " Run the statement in the engine to see it").toString();
	}
}
