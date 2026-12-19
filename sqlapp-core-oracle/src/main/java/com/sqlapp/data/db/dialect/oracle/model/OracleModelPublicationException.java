/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.model;

import com.sqlapp.jdbc.bulk.MigrationModelPublicationException;

/** Oracle per-model publication evidence, without driver row values. */
public final class OracleModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	OracleModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("Oracle", outcome, target, cause);
	}
}
