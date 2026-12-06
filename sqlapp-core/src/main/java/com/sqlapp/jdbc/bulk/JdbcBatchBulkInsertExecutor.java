/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.DbDataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.JdbcParameterBinder;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.iterator.IteratorCloseUtils;

/** Portable streaming bulk executor based on {@link PreparedStatement} batches. */
public class JdbcBatchBulkInsertExecutor implements BulkInsertExecutor {
	private static final int DEFAULT_BATCH_SIZE = 1_000;
	private final Dialect dialect;

	public JdbcBatchBulkInsertExecutor(final Dialect dialect) {
		this.dialect = java.util.Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public long execute(final Connection connection, final Table table,
			final BulkOption options) throws SQLException {
		java.util.Objects.requireNonNull(connection, "connection");
		java.util.Objects.requireNonNull(table, "table");
		validateOptions(options);
		final BulkOption effective = options == null ? BulkOption.defaults() : options;
		final List<Column> columns = writableColumns(table, effective);
		for (var column : columns) {
			var type = typedDbDataType(column);
			if (type != null && type.getJdbcTypeHandler() instanceof com.sqlapp.data.db.datatype.IntervalTypeHandler interval
					&& !interval.supportsJdbcBinding(column))
				throw new IllegalArgumentException("Column " + column.getName() + " requires NATIVE transport; JDBC_BATCH cannot bind this interval declaration");
		}
		final int batchSize = effective.getBatchSize() == null
				? DEFAULT_BATCH_SIZE : effective.getBatchSize();
		if (batchSize <= 0) {
			throw new IllegalArgumentException("batchSize must be greater than zero");
		}
		final Iterator<Row> rows = table.getRows().iterator();
		Throwable failure = null;
		try (PreparedStatement statement = connection.prepareStatement(
				createInsertSql(table, columns))) {
			if (effective.getBulkCopyTimeout() != null) {
				statement.setQueryTimeout(effective.getBulkCopyTimeout());
			}
			long affected = 0;
			int pending = 0;
			while (rows.hasNext()) {
				bind(statement, rows.next(), columns);
				statement.addBatch();
				pending++;
				if (pending == batchSize) {
					affected = addCount(affected, countBatchRows(statement.executeBatch()));
					pending = 0;
				}
			}
			if (pending > 0) {
				affected = addCount(affected, countBatchRows(statement.executeBatch()));
			}
			return affected;
		} catch (SQLException | RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			try {
				IteratorCloseUtils.close(failure, rows);
			} catch (final RuntimeException closeFailure) {
				throw new SQLException("Failed to close JDBC batch rows", closeFailure);
			}
		}
	}

	protected List<Column> writableColumns(final Table table,
			final BulkOption options) {
		final List<Column> columns = new ArrayList<>();
		for (final Column column : table.getColumns()) {
			if (!column.isHidden() && CommonUtils.isEmpty(column.getFormula())
					&& (!column.isIdentity() || options.isKeepIdentity())) {
				columns.add(column);
			}
		}
		if (columns.isEmpty()) {
			throw new IllegalArgumentException(
					"No writable JDBC batch columns: " + table.getName());
		}
		return columns;
	}

	protected String createInsertSql(final Table table, final List<Column> columns) {
		final Table insertTable = new Table(table.getName())
				.setCatalogName(table.getCatalogName()).setSchemaName(table.getSchemaName());
		for (final Column source : columns) {
			final Column column = source.clone();
			// JDBC bulk binds every selected value explicitly. Remove generation
			// metadata so the regular INSERT factory preserves that contract.
			column.setIdentity(false).setDefaultValue(null);
			if (column.getDataType().isAutoIncrementable()) {
				column.setDataType(column.getDataType().getSurrogate());
			}
			insertTable.getColumns().add(column);
		}
		final var registry = dialect.createSqlFactoryRegistry();
		// This executor binds by position, independently of column names. Named
		// expressions cannot safely represent quoted identifiers containing spaces.
		registry.getTableOptions().setParameterExpression((column, defaultValue) -> "?");
		// Bulk copy binds source values, including audit timestamps and version
		// counters; ordinary CRUD conventions must not replace them with literals.
		registry.getTableOptions().setCreatedAtColumn(column -> false);
		registry.getTableOptions().setUpdatedAtColumn(column -> false);
		registry.getTableOptions().setOptimisticLockColumn(column -> false);
		final var nodes = registry.createSqlNodes(insertTable, SqlType.INSERT);
		if (nodes.isEmpty()) {
			throw new IllegalStateException("No INSERT SQL factory is available for "
					+ dialect.getClass().getName());
		}
		return nodes.get(0).eval(insertTable.newRow()).getSql();
	}

	protected void bind(final PreparedStatement statement, final Row row,
			final List<Column> columns) throws SQLException {
		for (int i = 0; i < columns.size(); i++) {
			final Column column = columns.get(i);
			bindValue(statement, i + 1, column, row.get(column));
		}
	}

	/**
	 * Binds one value with the JDBC type handler of the column's data type, the
	 * same binding used for typed parameters elsewhere. Values of columns without
	 * a concrete dialect type (no data type, DOMAIN, no registered handler, or
	 * OTHER whose handler has not opted into column binding) are bound by their
	 * Java class.
	 *
	 * @param statement statement
	 * @param index     one-based parameter index
	 * @param column    target column
	 * @param value     value to bind
	 * @throws SQLException when binding fails
	 */
	protected void bindValue(final PreparedStatement statement, final int index,
			final Column column, final Object value) throws SQLException {
		final DbDataType<?> dbDataType = typedDbDataType(column);
		if (dbDataType == null) {
			JdbcParameterBinder.bind(statement, dialect, null, index, value);
		} else {
			dbDataType.getJdbcTypeHandler().setObject(statement, index, value, column);
		}
	}

	private DbDataType<?> typedDbDataType(final Column column) {
		final DataType type = column.getDataType();
		if (type == null || type.isDomain()) {
			return null;
		}
		final DbDataType<?> dbDataType = dialect.getDbDataTypes().getDbType(type);
		if (type.isOther() && (dbDataType == null || dbDataType.getJdbcTypeHandler() == null
				|| !dbDataType.getJdbcTypeHandler().supportsOtherJdbcBinding())) return null;
		if (column.getArrayDimension() > 0 && dbDataType != null
				&& !(dbDataType.getJdbcTypeHandler() instanceof com.sqlapp.data.db.datatype.IntervalTypeHandler))
			return null;
		return dbDataType == null || dbDataType.getJdbcTypeHandler() == null ? null : dbDataType;
	}

	/** Returns the affected row count from a successful JDBC batch result. */
	protected long countBatchRows(final int[] counts) throws SQLException {
		long affected = 0;
		for (final int value : counts) {
			if (value == Statement.EXECUTE_FAILED) {
				throw new SQLException("A JDBC bulk batch entry failed");
			}
			if (value < 0 && value != Statement.SUCCESS_NO_INFO) {
				throw new SQLException("JDBC bulk returned an invalid update count: " + value);
			}
			affected = addCount(affected,
					value == Statement.SUCCESS_NO_INFO ? 1 : value);
		}
		return affected;
	}

	private static long addCount(final long current, final long added) throws SQLException {
		try {
			return Math.addExact(current, added);
		} catch (ArithmeticException e) {
			throw new SQLException("JDBC bulk affected row count exceeds the supported range", e);
		}
	}

	protected void validateOptions(final BulkOption options) {
		if (options != null && (options.isAllowEncryptedValueModifications()
				|| options.isCheckConstraints() || options.isFireTriggers()
				|| options.isTableLock() || options.isUseTransaction())) {
			throw new IllegalArgumentException(
					"JDBC batch does not support the requested vendor bulk options");
		}
	}
}
