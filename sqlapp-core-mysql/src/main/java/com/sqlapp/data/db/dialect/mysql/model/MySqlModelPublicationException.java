/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.model;

import com.sqlapp.jdbc.bulk.MigrationModelPublicationException;

/** Safe publication evidence without driver messages or row values. */
public final class MySqlModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	MySqlModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("MySQL", outcome, target, cause);
	}
}
