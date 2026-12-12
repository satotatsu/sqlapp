/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mariadb.model;

import java.util.Locale;
import java.util.Set;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.mariadb.sql.MariadbCreateTableFactory;
import com.sqlapp.data.db.dialect.mysql.model.AbstractMySqlFamilyMigrationModelExecutor;
import com.sqlapp.data.db.dialect.mysql.model.MySqlModelSqlBuilder;
import com.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableFactory;
import com.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import com.sqlapp.jdbc.bulk.MigrationModelPublicationException;

/** MariaDB 10.5+ with native NO PAD keys and MariaDB catalog/default semantics. */
public final class MariadbMigrationModelExecutor extends AbstractMySqlFamilyMigrationModelExecutor {
	public MariadbMigrationModelExecutor(Dialect dialect) { super(dialect); }
	@Override protected String outputCollation() { return "utf8mb4_nopad_bin"; }
	@Override protected String ownershipNamespace() { return "sqlapp-mariadb"; }
	// MariaDB represents DEFAULT NULL as the unquoted text NULL; a string literal is 'NULL'.
	@Override protected String columnDefaultExpression() { return "NULLIF(COLUMN_DEFAULT,'NULL')"; }
	@Override protected String connectionSettingsHint() {
		return "configure MariaDB JDBC connectionTimeZone=UTC, forceConnectionTimeZoneToSession=true and character_set_connection=utf8mb4";
	}
	@Override protected void validateSessionModes(Set<String> modes) {
		if (modes.contains("ORACLE") || modes.contains("EMPTY_STRING_IS_NULL"))
			throw new IllegalArgumentException("MariaDB Transform does not support ORACLE or EMPTY_STRING_IS_NULL SQL modes");
	}
	@Override protected String castBackType(String type) {
		// Older supported MariaDB has CAST AS DOUBLE but no CAST AS FLOAT.
		// Comparing a stored FLOAT as DOUBLE preserves its actual binary value.
		return type.toLowerCase(Locale.ROOT).startsWith("float") ? "DOUBLE" : mysqlCastType(type);
	}
	@Override protected MySqlCreateTableFactory tableFactory() {
		return new MariadbCreateTableFactory() {
			@Override protected MySqlSqlBuilder newSqlBuilder(Dialect dialect) { return new MySqlModelSqlBuilder(dialect); }
		};
	}
	@Override protected MigrationModelPublicationException publicationFailure(MigrationModelPublicationException.Outcome outcome, String target, Throwable cause) {
		return new MariadbModelPublicationException(outcome, target, cause);
	}
}
