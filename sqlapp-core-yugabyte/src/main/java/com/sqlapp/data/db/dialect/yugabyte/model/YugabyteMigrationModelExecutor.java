/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.yugabyte.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelTransactionEvidence;

/** YSQL PG15 with transactional DDL and advisory locks enabled. */
public final class YugabyteMigrationModelExecutor extends PostgresMigrationModelExecutor {
	public YugabyteMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String managementMarkerPrefix() {
		return "sqlapp-yugabyte-transform:1";
	}

	@Override
	protected boolean useModelSavepoints() {
		return false;
	}

	@Override
	protected MigrationModelExecutionSettings.Replacement defaultReplacement() {
		return MigrationModelExecutionSettings.Replacement.DELETE;
	}

	@Override
	protected void lockOutput(Connection connection, int key) throws SQLException {
		// A blocking advisory-lock RPC can outlive lock_timeout in YSQL. Try-locks
		// retain transaction scope while giving sqlapp a bounded contention wait.
		long started = System.nanoTime();
		long timeout = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(lockTimeoutMillis());
		while (true) {
			try (var statement = connection.prepareStatement("SELECT pg_try_advisory_xact_lock(?, ?)")) {
				statement.setInt(1, LOCK_KEY);
				statement.setInt(2, key);
				try (var rows = statement.executeQuery()) {
					if (!rows.next())
						throw new SQLException("Cannot determine YugabyteDB Transform output lock status");
					boolean acquired = rows.getBoolean(1);
					if (rows.wasNull())
						throw new SQLException("Cannot determine YugabyteDB Transform output lock status");
					if (acquired)
						return;
				}
			}
			if (System.nanoTime() - started >= timeout)
				throw new SQLException("YugabyteDB Transform output lock wait exceeded lockTimeout", "55P03");
			try {
				Thread.sleep(Math.min(25, lockTimeoutMillis()));
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new SQLException("Interrupted while waiting for YugabyteDB Transform output lock", "57014",
						interrupted);
			}
		}
	}

	@Override
	protected void validateExecutionConnection(Connection connection) throws SQLException {
		if (connection.isReadOnly())
			throw new IllegalArgumentException("YugabyteDB Transform requires a writable connection");
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
				SELECT current_setting('yb_ddl_transaction_block_enabled',true),
				       current_setting('yb_disable_ddl_transaction_block_for_read_committed',true),
				       current_setting('yb_enable_advisory_locks',true),
				       current_setting('transaction_read_only')
				""")) {
			if (!rows.next() || !"on".equals(rows.getString(1)) || !"off".equals(rows.getString(2))
					|| !"on".equals(rows.getString(3)) || !"off".equals(rows.getString(4)))
				throw new IllegalArgumentException(
						"YugabyteDB Transform requires transactional DDL and advisory locks enabled, "
								+ "yb_disable_ddl_transaction_block_for_read_committed=off and a read-write transaction. "
								+ "Configure these server capabilities explicitly; sqlapp does not enable experimental features.");
		}
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException(
					"YugabyteDB TRUNCATE is not transactional; set replacement=DELETE for Transform");
		super.beginRun(connection, models, settings);
	}

	@Override
	public MigrationModelTransactionEvidence transactionEvidence(Connection connection) throws SQLException {
		// PostgreSQL local XIDs do not describe the outcome of the distributed DocDB
		// transaction.
		return new MigrationModelTransactionEvidence(dialect.getProductName(),
				connection.getMetaData().getDatabaseProductVersion(), null, null, null,
				executionSettings().replacement(), lockTimeoutMillis());
	}
}
