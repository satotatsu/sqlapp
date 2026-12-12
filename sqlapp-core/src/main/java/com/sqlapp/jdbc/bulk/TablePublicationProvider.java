/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Table;

/**
 * Dialect-owned publication of one verified table; never promises a multi-table
 * transaction.
 */
public interface TablePublicationProvider {
	record Snapshot(String objectId, String structureFingerprint) {
	}

	boolean supports(Dialect dialect);

	/**
	 * Batch inspection; absent objects have no entry. Reject unsupported
	 * storage/dependencies.
	 */
	Map<String, Snapshot> inspect(Connection connection, List<Table> tables) throws SQLException;

	void createStage(Connection connection, Table target, Table stage) throws SQLException;

	void publish(Connection connection, Table target, Table stage, Snapshot expectedTarget, Snapshot expectedStage)
			throws SQLException;

	void dropStage(Connection connection, Table stage, String expectedObjectId) throws SQLException;

	static String identity(Table table) {
		String schema = java.util.Objects.requireNonNull(table.getSchemaName(), "schemaName");
		return schema.length() + ":" + schema + table.getName();
	}

	static TablePublicationProvider resolve(Dialect dialect) {
		var providers = ServiceLoader.load(TablePublicationProvider.class).stream().map(ServiceLoader.Provider::get)
				.filter(provider -> provider.supports(dialect)).toList();
		if (providers.size() != 1)
			throw new IllegalArgumentException(
					"TABLE_REPLACE requires one table publication provider for " + dialect.getProductName());
		return providers.getFirst();
	}
}
