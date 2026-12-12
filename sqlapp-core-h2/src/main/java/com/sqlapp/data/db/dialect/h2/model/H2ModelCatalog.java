/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.h2.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Set-based catalog preflight; never queries each existing output separately.
 */
final class H2ModelCatalog {
	record Name(String schema, String table) {
	}

	record ColumnInfo(String name, String type, Long length, Integer precision, Integer scale,
			Integer datetimePrecision, boolean nullable) {
	}

	static final class Output {
		final String type;
		final String remarks;
		final List<ColumnInfo> columns = new ArrayList<>();
		final List<String> primaryKey = new ArrayList<>();
		boolean unsafe;

		Output(String type, String remarks) {
			this.type = type;
			this.remarks = remarks;
		}
	}

	private static final String COLUMN_FIELDS = "TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, DATA_TYPE, "
			+ "CHARACTER_MAXIMUM_LENGTH, NUMERIC_PRECISION, NUMERIC_SCALE, DATETIME_PRECISION, IS_NULLABLE, "
			+ "COLUMN_DEFAULT, IS_IDENTITY, IS_GENERATED, DOMAIN_NAME, COLUMN_ON_UPDATE";

	private H2ModelCatalog() {
	}

	static Map<Name, Output> read(Connection connection, List<Name> names) throws SQLException {
		Map<Name, Output> outputs = new LinkedHashMap<>();
		query(connection, "SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_TYPE, REMARKS FROM INFORMATION_SCHEMA.TABLES WHERE "
				+ condition(names, "TABLE_SCHEMA", "TABLE_NAME"), names, rows -> {
					outputs.put(new Name(rows.getString(1), rows.getString(2)),
							new Output(rows.getString(3), rows.getString(4)));
				});
		query(connection,
				"SELECT " + COLUMN_FIELDS + " FROM INFORMATION_SCHEMA.COLUMNS WHERE "
						+ condition(names, "TABLE_SCHEMA", "TABLE_NAME")
						+ " ORDER BY TABLE_SCHEMA, TABLE_NAME, ORDINAL_POSITION",
				names, rows -> {
					Output output = outputs.get(new Name(rows.getString(1), rows.getString(2)));
					if (output != null) {
						output.columns.add(column(rows));
						output.unsafe |= rows.getString(10) != null || !"NO".equals(rows.getString(11))
								|| !"NEVER".equals(rows.getString(12)) || rows.getString(13) != null
								|| rows.getString(14) != null;
					}
				});
		query(connection, "SELECT c.TABLE_SCHEMA, c.TABLE_NAME, c.CONSTRAINT_TYPE, k.COLUMN_NAME "
				+ "FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS c LEFT JOIN INFORMATION_SCHEMA.KEY_COLUMN_USAGE k "
				+ "ON c.CONSTRAINT_CATALOG=k.CONSTRAINT_CATALOG AND c.CONSTRAINT_SCHEMA=k.CONSTRAINT_SCHEMA "
				+ "AND c.CONSTRAINT_NAME=k.CONSTRAINT_NAME WHERE " + condition(names, "c.TABLE_SCHEMA", "c.TABLE_NAME")
				+ " ORDER BY c.TABLE_SCHEMA, c.TABLE_NAME, k.ORDINAL_POSITION", names, rows -> {
					Output output = outputs.get(new Name(rows.getString(1), rows.getString(2)));
					if (output != null) {
						if ("PRIMARY KEY".equals(rows.getString(3)))
							output.primaryKey.add(rows.getString(4));
						else
							output.unsafe = true;
					}
				});
		markUnsafe(connection,
				"SELECT TABLE_SCHEMA, TABLE_NAME FROM INFORMATION_SCHEMA.INDEXES WHERE IS_GENERATED=FALSE AND ("
						+ condition(names, "TABLE_SCHEMA", "TABLE_NAME") + ")",
				names, outputs);
		markUnsafe(connection, "SELECT EVENT_OBJECT_SCHEMA, EVENT_OBJECT_TABLE FROM INFORMATION_SCHEMA.TRIGGERS WHERE "
				+ condition(names, "EVENT_OBJECT_SCHEMA", "EVENT_OBJECT_TABLE"), names, outputs);
		markUnsafe(connection, "SELECT p.TABLE_SCHEMA, p.TABLE_NAME FROM INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS r "
				+ "JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS p ON r.UNIQUE_CONSTRAINT_CATALOG=p.CONSTRAINT_CATALOG "
				+ "AND r.UNIQUE_CONSTRAINT_SCHEMA=p.CONSTRAINT_SCHEMA AND r.UNIQUE_CONSTRAINT_NAME=p.CONSTRAINT_NAME WHERE "
				+ condition(names, "p.TABLE_SCHEMA", "p.TABLE_NAME"), names, outputs);
		return outputs;
	}

	static List<ColumnInfo> stageColumns(Connection connection, Name name) throws SQLException {
		List<ColumnInfo> columns = new ArrayList<>();
		query(connection,
				"SELECT " + COLUMN_FIELDS + " FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=? AND TABLE_NAME=? "
						+ "ORDER BY ORDINAL_POSITION",
				List.of(name), rows -> columns.add(column(rows)));
		return columns;
	}

	private static ColumnInfo column(java.sql.ResultSet rows) throws SQLException {
		return new ColumnInfo(rows.getString(3), rows.getString(4), rows.getObject(5, Long.class),
				rows.getObject(6, Integer.class), rows.getObject(7, Integer.class), rows.getObject(8, Integer.class),
				"YES".equals(rows.getString(9)));
	}

	private static void markUnsafe(Connection connection, String sql, List<Name> names, Map<Name, Output> outputs)
			throws SQLException {
		query(connection, sql, names, rows -> {
			Output output = outputs.get(new Name(rows.getString(1), rows.getString(2)));
			if (output != null)
				output.unsafe = true;
		});
	}

	private static String condition(List<Name> names, String schema, String table) {
		return String.join(" OR ",
				java.util.Collections.nCopies(names.size(), "(" + schema + "=? AND " + table + "=?)"));
	}

	@FunctionalInterface
	private interface Row {
		void accept(java.sql.ResultSet rows) throws SQLException;
	}

	private static void query(Connection connection, String sql, List<Name> names, Row consumer) throws SQLException {
		try (var statement = connection.prepareStatement(sql)) {
			int index = 1;
			for (var name : names) {
				statement.setString(index++, name.schema());
				statement.setString(index++, name.table());
			}
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					consumer.accept(rows);
			}
		}
	}
}
