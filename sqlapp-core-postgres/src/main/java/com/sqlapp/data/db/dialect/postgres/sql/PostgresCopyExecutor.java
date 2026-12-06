package com.sqlapp.data.db.dialect.postgres.sql;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

import org.postgresql.PGConnection;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.CopyExecutor;
import com.sqlapp.jdbc.CopyResult;

/**
 * Native pgjdbc stream transfer, preserving caller ownership and server
 * notices.
 */
public final class PostgresCopyExecutor implements CopyExecutor {
	private final Dialect dialect;

	public PostgresCopyExecutor(Dialect dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public CopyResult copyFrom(Connection connection, Table table, Reader input) throws SQLException, IOException {
		return copyFrom(connection, operation(table, SqlType.COPY_FROM), input);
	}

	@Override
	public CopyResult copyTo(Connection connection, Table table, Writer output) throws SQLException, IOException {
		return copyTo(connection, operation(table, SqlType.COPY_TO), output);
	}

	private SqlOperation operation(Table table, SqlType type) {
		var operations = dialect.createSqlFactoryRegistry().createSqlRequired(table, type);
		if (operations.size() != 1)
			throw new IllegalArgumentException("Stream COPY requires exactly one operation.");
		return operations.getFirst();
	}

	@Override
	public CopyResult copyFrom(Connection connection, SqlOperation operation, Reader input)
			throws SQLException, IOException {
		Objects.requireNonNull(input, "input");
		String sql = sql(operation, SqlType.COPY_FROM, "FROM", "STDIN");
		var existing = warnings(connection);
		long count = connection.unwrap(PGConnection.class).getCopyAPI().copyIn(sql, input);
		return result(connection, count, existing);
	}

	@Override
	public CopyResult copyTo(Connection connection, SqlOperation operation, Writer output)
			throws SQLException, IOException {
		Objects.requireNonNull(output, "output");
		String sql = sql(operation, SqlType.COPY_TO, "TO", "STDOUT");
		var existing = warnings(connection);
		long count = connection.unwrap(PGConnection.class).getCopyAPI().copyOut(sql, output);
		return result(connection, count, existing);
	}

	private String sql(SqlOperation operation, SqlType type, String direction, String stream) {
		Objects.requireNonNull(operation, "operation");
		if (operation.getSqlType() != type)
			throw new IllegalArgumentException("Expected " + type + ", received " + operation.getSqlType());
		String sql = Objects.requireNonNull(operation.getSqlText(), "sqlText");
		var parsed = new PostgresObjectSql(sql);
		if (!parsed.first().equalsIgnoreCase("COPY") || parsed.split(";").size() != 1
				|| !new PostgresObjectSql(parsed.after(direction)).first().equalsIgnoreCase(stream))
			throw new IllegalArgumentException("Expected one COPY " + direction + " " + stream + " statement.");
		var suffix = new PostgresObjectSql(new PostgresObjectSql(parsed.after(direction)).skip(1));
		if (suffix.first().equalsIgnoreCase("WITH"))
			suffix = new PostgresObjectSql(suffix.after("WITH"));
		if (new PostgresObjectSql(parsed.skip(1)).first().equalsIgnoreCase("BINARY")
				|| suffix.first().equalsIgnoreCase("BINARY"))
			throw new IllegalArgumentException("Binary COPY requires pgjdbc's byte-stream API.");
		var options = new PostgresObjectSql(suffix.group());
		for (String option : options.split(",")) {
			var setting = new PostgresObjectSql(option);
			if (setting.first().equalsIgnoreCase("FORMAT")) {
				String format = new PostgresObjectSql(setting.after("FORMAT")).first();
				String normalized = PostgresObjectSql.identifier(format).toLowerCase(java.util.Locale.ROOT);
				if (!java.util.List.of("text", "csv", "json", "'text'", "'csv'", "'json'").contains(normalized))
					throw new IllegalArgumentException(
							"Reader/Writer COPY requires FORMAT text, csv or json; use pgjdbc's byte-stream API for binary COPY.");
			}
		}
		return sql;
	}

	private Set<SQLWarning> warnings(Connection connection) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Set<SQLWarning> warnings = Collections.newSetFromMap(new IdentityHashMap<>());
		for (SQLWarning warning = connection.getWarnings(); warning != null
				&& warnings.add(warning); warning = warning.getNextWarning()) {
			// Retain the existing warning identities without clearing caller state.
		}
		return warnings;
	}

	private CopyResult result(Connection connection, long count, Set<SQLWarning> existing) throws SQLException {
		var warnings = new ArrayList<CopyResult.Warning>();
		Set<SQLWarning> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		for (SQLWarning warning = connection.getWarnings(); warning != null
				&& visited.add(warning); warning = warning.getNextWarning()) {
			if (!existing.contains(warning))
				warnings.add(
						new CopyResult.Warning(warning.getMessage(), warning.getSQLState(), warning.getErrorCode()));
		}
		return new CopyResult(count, warnings);
	}
}
