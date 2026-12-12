/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.aurora.postgres.model;

import java.sql.Connection;
import java.sql.SQLException;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import com.sqlapp.data.db.dialect.postgres.model.PostgresModelConnections;

/** Experimental Aurora PostgreSQL 14–17 Transform, using the shared PostgreSQL transaction path. */
public final class AuroraPostgresMigrationModelExecutor extends PostgresMigrationModelExecutor {
	public AuroraPostgresMigrationModelExecutor(Dialect dialect) { super(dialect); }
	@Override protected String managementMarkerPrefix() { return "sqlapp-aurora-postgres-transform:1"; }
	@Override protected void validateExecutionConnection(Connection connection) throws SQLException {
		PostgresModelConnections.requireWriter(connection, dialect.getProductName());
	}
}
