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
 * Stage Schema metadata and lossless cast checks shared by model engines.
 * Engines own type rendering, quoting and exact comparison/length semantics.
 */
public final class MigrationModelStages {
	private MigrationModelStages() {
	}

	/**
	 * SQL expressions for engines without standard null-safe comparisons or
	 * lengths.
	 */
	public record SqlExpressions(BiFunction<Column, String, String> cast, BiFunction<String, String, String> different,
			Function<String, String> octetLength, Function<String, String> temporalText,
			BiFunction<Column, String, String> exceedsLength) {
		public SqlExpressions {
			java.util.Objects.requireNonNull(cast);
			java.util.Objects.requireNonNull(different);
			java.util.Objects.requireNonNull(octetLength);
			java.util.Objects.requireNonNull(temporalText);
			java.util.Objects.requireNonNull(exceedsLength);
		}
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
		validateConversions(connection, model, source, desired, stage, supported, quote, textComparison,
				new SqlExpressions((column, expression) -> "CAST(" + expression + " AS " + type.apply(column) + ")",
						(left, right) -> left + " IS DISTINCT FROM " + right,
						expression -> "OCTET_LENGTH(" + expression + ")",
						expression -> "CAST(" + expression + " AS VARCHAR)",
						(column, expression) -> (column.getDataType().isBinary() ? "OCTET_LENGTH" : "CHAR_LENGTH") + "("
								+ expression + ")>" + column.getLength()));
	}

	public static void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage, Set<DataType> supported, Function<String, String> quote,
			BiFunction<String, String, String> textComparison, SqlExpressions sql) throws SQLException {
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
			String name = quote.apply(original.getName()), converted = sql.cast().apply(column, name),
					back = sql.cast().apply(original, converted);
			String comparison = sql.different().apply(back, name);
			if (original.getDataType().isCharacter())
				comparison = textComparison.apply(back, name);
			// Casting back to fixed BINARY can restore zero padding that was lost.
			// Compare actual variable-width bytes as well, before that padding occurs.
			if (original.getDataType().isBinary()) {
				var bytes = new Column(original.getName()).setDataType(DataType.VARBINARY)
						.setLength(original.getLength());
				comparison = sql.different().apply(sql.cast().apply(bytes, converted), sql.cast().apply(bytes, name));
			}
			if (column.getDataType().isBinary())
				comparison += " OR "
						+ sql.different().apply(sql.octetLength().apply(converted), sql.octetLength().apply(name));
			if (original.getDataType() == DataType.TIME_WITH_TIMEZONE
					|| original.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE)
				comparison += " OR "
						+ sql.different().apply(sql.temporalText().apply(back), sql.temporalText().apply(name));
			if (column.getLength() != null && (column.getDataType().isCharacter() || column.getDataType().isBinary()))
				comparison += " OR " + sql.exceedsLength().apply(column, name);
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
