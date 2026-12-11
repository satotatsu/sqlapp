/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.model;

import java.sql.SQLException;

/** Safe publication evidence without driver messages or row values. */
public final class MySqlModelPublicationException extends SQLException {
	private static final long serialVersionUID = 1L;
	public enum Outcome { COMMIT_UNCERTAIN, ROLLBACK_UNCONFIRMED, PUBLISHED_CONNECTION_RESTORE_FAILED, PUBLISHED_CLEANUP_FAILED }
	private final Outcome outcome;
	private final String target;
	MySqlModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("MySQL model publication " + outcome + " for " + target + "; inspect output and lineage before retrying", cause);
		this.outcome = outcome; this.target = target;
	}
	public Outcome outcome() { return outcome; }
	public String target() { return target; }
}
