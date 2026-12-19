/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.model;

import java.util.List;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.jdbc.bulk.MigrationModelQuery;

/**
 * SQL Server places INSERT after the CTE prefix and before the outer SELECT.
 */
final class SqlServerModelQuery {
	private SqlServerModelQuery() {
	}

	static String select(Dialect dialect, String sql) {
		return MigrationModelQuery.select(dialect, sql);
	}

	static String stage(Dialect dialect, String sql, String target) {
		return MigrationModelQuery.stage(dialect, sql, target);
	}

	static String parameterCasts(String sql, List<String> types) {
		return MigrationModelQuery.parameterCasts(sql, types);
	}

	static String metadataQuery(String sql) {
		return MigrationModelQuery.metadataQuery(sql);
	}
}
