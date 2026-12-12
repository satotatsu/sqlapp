/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.aurora.mysql.model;

import java.sql.Connection;
import java.sql.SQLException;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.mysql.model.AbstractMySqlFamilyMigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelPublicationException;

/** Experimental Aurora MySQL 3.x/8.4 Transform using the compatible InnoDB path. */
public final class AuroraMySqlMigrationModelExecutor extends AbstractMySqlFamilyMigrationModelExecutor {
	public AuroraMySqlMigrationModelExecutor(Dialect dialect) { super(dialect); }
	@Override protected String outputCollation() { return "utf8mb4_0900_bin"; }
	@Override protected String ownershipNamespace() { return "sqlapp-aurora-mysql"; }
	@Override protected MigrationModelPublicationException publicationFailure(MigrationModelPublicationException.Outcome outcome, String target, Throwable cause) {
		return new AuroraMySqlModelPublicationException(outcome, target, cause);
	}
	@Override protected void validatePublicationConnection(Connection connection) throws SQLException {
		if (connection.isReadOnly())
			throw new IllegalArgumentException("Aurora MySQL Transform requires a writable JDBC connection to the writer instance");
		// Aurora manages this variable on writers/readers; read_only is not an equivalent check.
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT @@global.innodb_read_only")) {
			if (!rows.next()) throw new SQLException("Cannot determine Aurora MySQL writer status");
			int readOnly = rows.getInt(1);
			if (rows.wasNull() || (readOnly != 0 && readOnly != 1))
				throw new SQLException("Cannot determine Aurora MySQL writer status");
			if (readOnly == 1)
				throw new IllegalArgumentException("Aurora MySQL Transform cannot publish on a reader instance; connect to the writer endpoint");
		}
	}
}
