package com.sqlapp.data.db.dialect.databricks.bulk;

import java.sql.*;
import java.util.*;
import com.sqlapp.data.converter.DefaultConverter;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.bulk.*;
import com.sqlapp.jdbc.sql.BindParameter;
import com.sqlapp.util.iterator.IteratorCloseUtils;

/**
 * Bounded multirow transport composed from the shared INSERT_ROWS
 * generator/binder.
 */
public final class DatabricksBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	private static final int MAX_ROWS = 256, PARAMETER_BUDGET = 512;
	private final Dialect dialect;

	public DatabricksBulkInsertExecutor(Dialect dialect) {
		super(dialect);
		this.dialect = dialect;
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}

	@Override
	public long execute(Connection connection, Table table, BulkOption options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(table, "table");
		BulkOption effective = options == null ? BulkOption.defaults() : options;
		validateOptions(effective);
		if (effective.getInsertMethod() == BulkInsertMethod.JDBC_BATCH)
			return super.execute(connection, table, effective);
		List<Column> selected = writableColumns(table, effective);
		if (selected.size() > PARAMETER_BUDGET) {
			if (effective.getInsertMethod() == BulkInsertMethod.AUTO)
				return super.execute(connection, table, effective);
			throw new IllegalArgumentException(
					"Native bulk supports at most 512 writable columns; select JDBC_BATCH for wider rows");
		}
		Table render = new Table(table.getName()).setDialect(dialect).setCatalogName(table.getCatalogName())
				.setSchemaName(table.getSchemaName());
		Table values = new Table(table.getName()).setDialect(dialect);
		Map<String, String> aliases = new LinkedHashMap<>();
		Map<String, Column> bindings = new HashMap<>();
		for (Column source : selected) {
			if (source.getDataType() == null)
				throw new IllegalArgumentException("Bulk column needs a data type: " + source.getName());
			if (source.isIdentity() && source.getIdentityGenerationType() != IdentityGenerationType.ByDefault)
				throw new IllegalArgumentException(
						"GENERATED ALWAYS identity does not accept keepIdentity values: " + source.getName());
			Column physical = source.clone().setIdentity(false).setDefaultValue(null);
			if (physical.getDataType().isAutoIncrementable())
				physical.setDataType(physical.getDataType().getSurrogate());
			render.getColumns().add(physical);
			String alias = "_sqlapp_bulk_" + aliases.size();
			aliases.put(source.getName(), alias);
			bindings.put(alias, physical);
			values.getColumns().add(physical.clone().setName(alias).setConverter(new DefaultConverter())
					.setFormatter(new DefaultConverter()));
		}
		var registry = dialect.createSqlFactoryRegistry();
		registry.getTableOptions().setCreatedAtColumn(c -> false);
		registry.getTableOptions().setUpdatedAtColumn(c -> false);
		registry.getTableOptions().setOptimisticLockColumn(c -> false);
		registry.getTableOptions().setInsertableColumn(c -> true);
		registry.getTableOptions()
				.setParameterExpression((column, ignored) -> "/*" + aliases.get(column.getName()) + "*/NULL");
		var nodes = registry.createSqlNodes(render, SqlType.INSERT_ROWS);
		if (nodes.size() != 1)
			throw new IllegalStateException("Databricks native bulk requires one INSERT_ROWS operation");
		int requested = effective.getBatchSize() == null ? 1000 : effective.getBatchSize();
		int limit = Math.min(requested, Math.min(MAX_ROWS, PARAMETER_BUDGET / selected.size()));
		Iterator<Row> rows = table.getRows().iterator();
		Throwable failure = null;
		long total = 0;
		try {
			while (rows.hasNext()) {
				values.getRows().clear();
				while (values.getRows().size() < limit && rows.hasNext()) {
					Row source = rows.next(), row = values.newRow();
					for (int i = 0; i < selected.size(); i++)
						row.put(i, source.get(selected.get(i)));
					values.getRows().add(row);
				}
				var parameters = nodes.getFirst().eval(values);
				if (parameters.getParameterSize() != selected.size() * values.getRows().size())
					throw new IllegalStateException(
							"Native bulk binding count disagrees with the selected source values");
				for (var holder : parameters.getBindParameters()) {
					List<BindParameter> list = holder.getBindParameter() == null ? holder.getBindParameters()
							: List.of(holder.getBindParameter());
					for (BindParameter parameter : list) {
						String alias = parameter.getName();
						Column physical = bindings.get(alias);
						if (physical == null)
							throw new IllegalStateException("Unresolved native bulk binding: " + alias);
						parameter.setColumn(physical);
						parameter.setName(alias);
					}
				}
				try (PreparedStatement statement = connection.prepareStatement(parameters.getSql())) {
					if (effective.getBulkCopyTimeout() != null)
						statement.setQueryTimeout(effective.getBulkCopyTimeout());
					parameters.setBind(statement);
					int affected = statement.executeUpdate();
					SQLWarning warning = statement.getWarnings();
					if (warning != null)
						throw new SQLException("Databricks native INSERT reported a JDBC warning", warning);
					if (affected != values.getRows().size())
						throw new SQLException("Native INSERT row count mismatch: expected " + values.getRows().size()
								+ ", got " + affected);
					total = Math.addExact(total, affected);
				}
			}
			return total;
		} catch (SQLException | RuntimeException | Error ex) {
			failure = ex;
			throw ex;
		} finally {
			try {
				IteratorCloseUtils.close(failure, rows);
			} catch (RuntimeException ex) {
				throw new SQLException("Failed to close Databricks bulk rows", ex);
			}
		}
	}
}
