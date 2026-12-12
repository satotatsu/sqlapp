/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.alloydb.model;

import java.sql.Connection;
import java.sql.SQLException;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import com.sqlapp.data.db.dialect.postgres.model.PostgresModelConnections;

/** AlloyDB/Omni PostgreSQL 15–17 Transform, reusing the native PostgreSQL transaction path. */
public final class AlloyDBMigrationModelExecutor extends PostgresMigrationModelExecutor {
	public AlloyDBMigrationModelExecutor(Dialect dialect) { super(dialect); }
	@Override protected String managementMarkerPrefix() { return "sqlapp-alloydb-transform:1"; }
	@Override protected void validateExecutionConnection(Connection connection) throws SQLException {
		PostgresModelConnections.requireWriter(connection, dialect.getProductName());
	}
}
