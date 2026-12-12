/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.h2.model;

import java.sql.SQLException;

/** Safe publication evidence, without driver messages or row values. */
public final class H2ModelPublicationException extends SQLException {
	private static final long serialVersionUID = 1L;

	public enum Outcome {
		COMMIT_UNCERTAIN, ROLLBACK_UNCONFIRMED, PUBLISHED_CLEANUP_FAILED, PUBLISHED_CONNECTION_RESTORE_FAILED
	}

	private final Outcome outcome;
	private final String target;

	H2ModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("H2 model publication " + outcome + " for " + target + "; inspect output and lineage before retrying",
				cause);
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
