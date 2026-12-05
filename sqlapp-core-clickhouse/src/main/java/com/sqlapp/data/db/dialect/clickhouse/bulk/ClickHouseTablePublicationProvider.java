/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.bulk;

import static com.sqlapp.jdbc.bulk.TablePublicationProvider.identity;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.clickhouse.ClickHouse;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.TablePublicationProvider;
import com.sqlapp.util.MessageDigests;

/**
 * Atomic-database MergeTree exchanges, with UUID ownership and optimistic DDL
 * checks. Review inspection is batched. Inspection immediately around each
 * physical DDL deliberately checks only its objects: earlier exchanges change
 * their names and UUID ownership, and later publications must observe those
 * changes independently.
 */
public final class ClickHouseTablePublicationProvider implements TablePublicationProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof ClickHouse;
	}

	private String name(Table table) {
		var dialect = com.sqlapp.data.db.dialect.clickhouse.DialectHolder.defaultDialect;
		return dialect.quote(table.getSchemaName()) + "." + dialect.quote(table.getName());
	}

	@Override
	public Map<String, Snapshot> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("TABLE_REPLACE requires auto-commit.");
		var result = new LinkedHashMap<String, Snapshot>();
		if (tables.isEmpty())
			return result;
		var schemas = new LinkedHashSet<String>();
		var names = new LinkedHashSet<String>();
		for (var table : tables) {
			if (table.getSchemaName() == null)
				throw new IllegalArgumentException("Resolve the table schema before TABLE_REPLACE.");
			schemas.add(table.getSchemaName());
			names.add(table.getName());
		}
		String filter = " t.database IN (" + placeholders(schemas.size()) + ") AND t.name IN ("
				+ placeholders(names.size()) + ")";
		try (var statement = connection
				.prepareStatement("SELECT t.database,t.name,toString(t.uuid),t.create_table_query,t.engine,"
						+ "length(t.dependencies_table),d.engine FROM system.tables AS t INNER JOIN system.databases AS d ON t.database=d.name WHERE"
						+ filter)) {
			int index = 1;
			for (var schema : schemas)
				statement.setString(index++, schema);
			for (var table : names)
				statement.setString(index++, table);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String key = identity(new Table(rows.getString(2)).setSchemaName(rows.getString(1)));
					if (tables.stream().noneMatch(table -> identity(table).equals(key)))
						continue;
					if (!"Atomic".equals(rows.getString(7)) || !"MergeTree".equals(rows.getString(5))
							|| rows.getLong(6) != 0)
						throw new IllegalArgumentException(
								"TABLE_REPLACE requires Atomic/plain MergeTree without dependent materialized views: "
										+ key);
					result.put(key, new Snapshot(rows.getString(3), "sha256:" + MessageDigests.SHA256
							.checksumAsString(rows.getString(4).getBytes(java.nio.charset.StandardCharsets.UTF_8))));
				}
			}
		}
		try (var statement = connection
				.prepareStatement("SELECT database,`table` FROM system.row_policies WHERE database IN ("
						+ placeholders(schemas.size()) + ")")) {
			int index = 1;
			for (var schema : schemas)
				statement.setString(index++, schema);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					if (result.containsKey(identity(new Table(rows.getString(2)).setSchemaName(rows.getString(1)))))
						throw new IllegalArgumentException("TABLE_REPLACE does not support row policies: "
								+ rows.getString(1) + "." + rows.getString(2));
			}
		}
		return Map.copyOf(result);
	}

	private static String placeholders(int count) {
		return String.join(",", Collections.nCopies(count, "?"));
	}

	@Override
	public void createStage(Connection connection, Table target, Table stage) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE " + name(stage) + " AS " + name(target));
		}
	}

	@Override
	public void publish(Connection connection, Table target, Table stage, Snapshot expectedTarget,
			Snapshot expectedStage) throws SQLException {
		var before = inspect(connection, List.of(target, stage));
		if (!expectedTarget.equals(before.get(identity(target))) || !expectedStage.equals(before.get(identity(stage))))
			throw new IllegalStateException(
					"Table identity or structure changed before publication: " + identity(target));
		try (var statement = connection.createStatement()) {
			statement.execute("EXCHANGE TABLES " + name(target) + " AND " + name(stage));
		}
		var after = inspect(connection, List.of(target, stage));
		if (after.get(identity(target)) == null || after.get(identity(stage)) == null
				|| !expectedStage.objectId().equals(after.get(identity(target)).objectId())
				|| !expectedTarget.objectId().equals(after.get(identity(stage)).objectId()))
			throw new SQLException("Table exchange outcome is uncertain; inspect retained stages and UUIDs.");
	}

	@Override
	public void dropStage(Connection connection, Table stage, String expectedObjectId) throws SQLException {
		var actual = inspect(connection, List.of(stage)).get(identity(stage));
		if (actual == null)
			return;
		if (!expectedObjectId.equals(actual.objectId()))
			throw new IllegalStateException("Stage UUID changed; refusing cleanup: " + identity(stage));
		try (var statement = connection.createStatement()) {
			statement.execute("DROP TABLE " + name(stage) + " SYNC");
		}
	}
}
