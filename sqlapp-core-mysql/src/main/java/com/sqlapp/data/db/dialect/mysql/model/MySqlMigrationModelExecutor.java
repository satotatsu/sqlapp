/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.jdbc.bulk.MigrationModelPublicationException;

/** MySQL 8.0.19+ staged validation and per-model InnoDB publication. */
public final class MySqlMigrationModelExecutor extends AbstractMySqlFamilyMigrationModelExecutor {
	public MySqlMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String outputCollation() {
		return "utf8mb4_0900_bin";
	}

	@Override
	protected String ownershipNamespace() {
		return "sqlapp-mysql";
	}

	@Override
	protected MigrationModelPublicationException publicationFailure(MigrationModelPublicationException.Outcome outcome,
			String target, Throwable cause) {
		return new MySqlModelPublicationException(outcome, target, cause);
	}

	static String castType(String type) {
		return mysqlCastType(type);
	}
}
