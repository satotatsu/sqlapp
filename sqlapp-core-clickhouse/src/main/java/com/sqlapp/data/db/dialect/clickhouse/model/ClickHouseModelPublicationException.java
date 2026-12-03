/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.model;

import java.sql.SQLException;
import java.util.List;

/**
 * Recovery fields and report messages omit row values. The cause retains direct
 * JDBC diagnostics.
 */
public final class ClickHouseModelPublicationException extends SQLException {
	private static final long serialVersionUID = 1L;

	public enum State {
		UNCERTAIN, PUBLISHED_CLEANUP_FAILED, NOT_PUBLISHED_RETAINED
	}

	/**
	 * Retained or unacknowledged-cleanup stage; observedUuid is not a guarantee of
	 * current ownership or existence.
	 */
	public record RetainedStage(String name, String createdUuid, String observedUuid) implements java.io.Serializable {
	}

	/**
	 * replacementUuid/publishingStage are null when publication was not attempted.
	 */
	public record Details(State state, String target, String originalTargetUuid, String replacementUuid,
			String publishingStage, List<RetainedStage> retainedStages) implements java.io.Serializable {
		public Details {
			retainedStages = List.copyOf(retainedStages);
		}
	}

	private final Details details;

	ClickHouseModelPublicationException(Details details, Throwable cause) {
		super(summary(details), diagnostic(cause) == null ? null : diagnostic(cause).getSQLState(),
				diagnostic(cause) == null ? 0 : diagnostic(cause).getErrorCode(), cause);
		this.details = details;
	}

	public Details details() {
		return details;
	}

	private static SQLException diagnostic(Throwable cause) {
		SQLException fallback = null;
		for (int i = 0; cause != null && i < 64; i++, cause = cause.getCause()) {
			if (cause instanceof SQLException sql) {
				if (sql.getSQLState() != null || sql.getErrorCode() != 0)
					return sql;
				if (fallback == null)
					fallback = sql;
			}
		}
		return fallback;
	}

	private static String summary(Details details) {
		return "ClickHouse model publication " + details.state() + "; target=" + details.target()
				+ "; originalTargetUuid=" + details.originalTargetUuid() + "; replacementUuid="
				+ details.replacementUuid() + "; publishingStage=" + details.publishingStage() + "; retainedStages="
				+ details.retainedStages()
				+ ". Inspect names and UUIDs before retry or manual cleanup; no rollback is implied.";
	}
}
