/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.SQLException;

/**
 * Publication evidence safe to include in reports without driver row values.
 */
public class MigrationModelPublicationException extends SQLException {
	private static final long serialVersionUID = 1L;

	public enum Outcome {
		COMMIT_UNCERTAIN, ROLLBACK_UNCONFIRMED, PUBLISHED_CONNECTION_RESTORE_FAILED, PUBLISHED_CLEANUP_FAILED
	}

	private final Outcome outcome;
	private final String target;

	protected MigrationModelPublicationException(String product, Outcome outcome, String target, Throwable cause) {
		super(product + " model publication " + outcome + " for " + target
				+ "; inspect output and lineage before retrying", cause);
		this.outcome = outcome;
		this.target = target;
	}

	public Outcome outcome() {
		return outcome;
	}

	public String target() {
		return target;
	}
}
