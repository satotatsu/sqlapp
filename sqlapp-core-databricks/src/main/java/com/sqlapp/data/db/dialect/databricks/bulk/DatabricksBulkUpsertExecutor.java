/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.bulk;

import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.bulk.*;

/**
 * Loads an owned Delta staging table, then atomically applies one MERGE to the
 * target. Staging DDL and loading are separate commits; caller transactions are
 * unsupported.
 */
public class DatabricksBulkUpsertExecutor implements BulkUpsertExecutor {
	private final Dialect dialect;

	public DatabricksBulkUpsertExecutor(Dialect dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}

	@Override
	public long execute(Connection connection, Table table, BulkUpsertOption options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(table, "table");
		BulkUpsertOption option = options == null ? BulkUpsertOption.defaults() : options;
		if (option.isUseTransaction() || option.getBulkOption().isUseTransaction())
			throw new IllegalArgumentException(
					"Databricks bulk upsert requires useTransaction=false; staging and MERGE are separate commits");
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("Databricks bulk upsert requires an auto-commit connection");
		if (option.getBulkOption().isAllowEncryptedValueModifications() || option.getBulkOption().isCheckConstraints()
				|| option.getBulkOption().isFireTriggers() || option.getBulkOption().isTableLock())
			throw new IllegalArgumentException("Unsupported Databricks bulk options");
		if (table.getColumns().stream().anyMatch(Column::isIdentity))
			throw new UnsupportedOperationException("Databricks bulk MERGE into identity tables is unsupported");
		for (String identifier : new String[] { table.getCatalogName(), table.getSchemaName(), table.getName() })
			if (identifier == null || identifier.isBlank())
				throw new IllegalArgumentException("Databricks bulk upsert requires catalog, schema and table names");
		BulkUpsertPlan plan = BulkUpsertPlan.resolve(table, option);
		String stageName = option.getStagingTableName();
		if (stageName == null)
			stageName = "sqlapp_stage_" + UUID.randomUUID().toString().replace("-", "");
		if (!stageName.matches("[A-Za-z_][A-Za-z0-9_]*") || stageName.equalsIgnoreCase(table.getName()))
			throw new IllegalArgumentException("Staging name must be a simple identifier distinct from the target");
		Table staging = plan.createStagingTable(stageName).setCatalogName(table.getCatalogName())
				.setSchemaName(table.getSchemaName());
		Table ddl = new Table(stageName).setCatalogName(table.getCatalogName()).setSchemaName(table.getSchemaName());
		for (Column column : plan.getStagingColumns()) {
			ddl.getColumns()
					.add(column.clone().setIdentity(false).setFormula(null).setDefaultValue(null).setNotNull(false));
		}
		var registry = dialect.createSqlFactoryRegistry();
		var create = registry.createSql(ddl, SqlType.CREATE);
		boolean created = false;
		Throwable failure = null;
		try (Statement statement = connection.createStatement()) {
			for (var operation : create)
				statement.execute(operation.getSqlText());
			created = true;
			new DatabricksBulkInsertProvider().create(dialect).execute(connection, staging, option.getBulkOption());
			// The shared planner validates the entire source before target changes begin.
			return statement.executeLargeUpdate(mergeSql(table, staging, plan));
		} catch (SQLException | RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			// A failed CREATE never grants ownership of an existing staging table.
			if (created) {
				try (Statement cleanup = connection.createStatement()) {
					cleanup.execute("DROP TABLE " + name(staging));
				} catch (SQLException | RuntimeException e) {
					if (failure != null)
						failure.addSuppressed(e);
					else
						throw e;
				}
			}
		}
	}

	private String mergeSql(Table table, Table staging, BulkUpsertPlan plan) {
		StringBuilder sql = new StringBuilder("MERGE INTO ").append(name(table)).append(" AS t USING ")
				.append(name(staging)).append(" AS s ON ");
		sql.append(plan.getKeyColumns().stream().map(c -> "t." + quote(c) + " = s." + quote(c))
				.collect(Collectors.joining(" AND ")));
		if (plan.getOption().isUpdateWhenMatched() && !plan.getUpdateColumns().isEmpty()) {
			sql.append(" WHEN MATCHED THEN UPDATE SET ").append(plan.getUpdateColumns().stream()
					.map(c -> "t." + quote(c) + " = s." + quote(c)).collect(Collectors.joining(", ")));
		}
		if (plan.getOption().isInsertWhenNotMatched()) {
			sql.append(" WHEN NOT MATCHED THEN INSERT (")
					.append(plan.getStagingColumns().stream().map(this::quote).collect(Collectors.joining(", ")))
					.append(") VALUES (").append(plan.getStagingColumns().stream().map(c -> "s." + quote(c))
							.collect(Collectors.joining(", ")))
					.append(")");
		}
		return sql.toString();
	}

	private String quote(Column column) {
		return dialect.quote(column.getName());
	}

	private String name(Table table) {
		return dialect.getObjectFullName(table.getCatalogName(), table.getSchemaName(), table.getName());
	}
}
