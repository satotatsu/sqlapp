/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.BiFunction;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.migration.MigrationModel;

/**
 * Stage Schema metadata and lossless cast checks shared by H2 and HSQLDB.
 * Engines own type rendering, quoting and exact character comparisons.
 */
public final class MigrationModelStages {
	private MigrationModelStages() {
	}

	public static Table read(Connection connection, Dialect dialect, String relation) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT * FROM " + relation + " WHERE 1=0")) {
			return describe(dialect, rows.getMetaData());
		}
	}

	/** Metadata-only query description: the model SELECT is not executed. */
	public static Table describe(Dialect dialect, java.sql.ResultSetMetaData metadata) throws SQLException {
		if (metadata == null)
			throw new SQLException("Cannot determine model query column metadata before staging");
		Table table = new Table();
		table.setDialect(dialect);
		var labels = new ArrayList<String>();
		for (int i = 1; i <= metadata.getColumnCount(); i++) {
			String label = metadata.getColumnLabel(i);
			if (labels.stream().anyMatch(previous -> previous.equalsIgnoreCase(label)))
				throw new IllegalArgumentException("Ambiguous model result column labels: " + label);
			labels.add(label);
		}
		com.sqlapp.util.DbUtils.setColumnMetadata(dialect, metadata, table);
		for (int i = 1; i <= metadata.getColumnCount(); i++) {
			Column column = table.getColumns().get(i - 1);
			if ("NULL".equals(metadata.getColumnTypeName(i)))
				column.setDataType(DataType.NULL);
			if (column.getDataType() == DataType.TIME || column.getDataType() == DataType.TIMESTAMP
					|| column.getDataType() == DataType.TIME_WITH_TIMEZONE
					|| column.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE)
				column.setLength((long) metadata.getScale(i)).setScale(null);
		}
		return table;
	}

	public static Column find(Table table, String name) {
		return table.getColumns().stream().filter(c -> c.getName().equalsIgnoreCase(name)).findFirst().orElseThrow();
	}

	public static void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage, Set<DataType> supported, Function<Column, String> type, Function<String, String> quote,
			BiFunction<String, String, String> textComparison) throws SQLException {
		List<String> rules = new ArrayList<>();
		for (var column : desired.getColumns()) {
			Column original = find(source, column.getName());
			if (original.getDataType() == DataType.NULL) {
				rules.add("0");
				continue;
			}
			if (!supported.contains(original.getDataType()))
				throw new IllegalArgumentException(
						"Unsupported model source conversion type: " + original.getDataType());
			String name = quote.apply(original.getName()),
					back = "CAST(CAST(" + name + " AS " + type.apply(column) + ") AS " + type.apply(original) + ")";
			String comparison = back + " IS DISTINCT FROM " + name;
			if (original.getDataType().isCharacter())
				comparison = textComparison.apply(back, name);
			// Casting back to fixed BINARY can restore zero padding that was lost.
			// Compare actual variable-width bytes as well, before that padding occurs.
			if (original.getDataType().isBinary()) {
				String bytes = type.apply(
						new Column(original.getName()).setDataType(DataType.VARBINARY).setLength(original.getLength()));
				comparison = "CAST(CAST(" + name + " AS " + type.apply(column) + ") AS " + bytes
						+ ") IS DISTINCT FROM CAST(" + name + " AS " + bytes + ")";
			}
			if (column.getDataType().isBinary())
				comparison += " OR OCTET_LENGTH(CAST(" + name + " AS " + type.apply(column)
						+ ")) IS DISTINCT FROM OCTET_LENGTH(" + name + ")";
			if (original.getDataType() == DataType.TIME_WITH_TIMEZONE
					|| original.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE)
				comparison += " OR CAST(" + back + " AS VARCHAR) IS DISTINCT FROM CAST(" + name + " AS VARCHAR)";
			if (column.getLength() != null && (column.getDataType().isCharacter() || column.getDataType().isBinary()))
				comparison += " OR " + (column.getDataType().isBinary() ? "OCTET_LENGTH" : "CHAR_LENGTH") + "(" + name
						+ ")>" + column.getLength();
			rules.add("SUM(CASE WHEN " + name + " IS NOT NULL AND (" + comparison + ") THEN 1 ELSE 0 END)");
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT " + String.join(",", rules) + " FROM " + stage)) {
			rows.next();
			for (int i = 0; i < desired.getColumns().size(); i++)
				if (rows.getLong(i + 1) != 0)
					throw new IllegalArgumentException("Model " + model.name()
							+ " has values that change when cast to declared column "
							+ desired.getColumns().get(i).getName() + "; convert them explicitly in the model SELECT");
		}
	}
}
