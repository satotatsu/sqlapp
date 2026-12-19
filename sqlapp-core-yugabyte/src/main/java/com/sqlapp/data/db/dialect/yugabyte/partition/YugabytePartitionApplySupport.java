/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.yugabyte.partition;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;

import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionApplySupport;
import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionKey;

/**
 * Partition maintenance on YugabyteDB YSQL. It is the PostgreSQL support with
 * the differences checked on YugabyteDB 2025.2 and 2026.1:
 * <ul>
 * <li>An apply changes nothing unless DDL runs in the transaction of the apply,
 * which needs {@code yb_ddl_transaction_block_enabled} on (the
 * {@code ysql_yb_ddl_transaction_block_enabled} flag of the tablet servers).
 * Without it a failed run can leave a part of its DDL.</li>
 * <li>Archive and drop lock the table with {@code LOCK TABLE ... IN ACCESS
 * EXCLUSIVE MODE}, which needs table-level locks
 * ({@code enable_object_locking_for_table_locks}); without them the lock fails
 * and nothing is changed.</li>
 * <li>On 2025.2 a lock wait ignores {@code lock_timeout}: it ends with SQLSTATE
 * {@code XX000} after about two seconds (2026.1 ends it at {@code lock_timeout}
 * with {@code 55P03}). The wait of {@link #lock} therefore tries the lock
 * repeatedly instead of waiting for it.</li>
 * <li>Identity: each node of a cluster has its own {@code system_identifier} in
 * {@code pg_control_system()}, so the cluster is identified by the
 * {@code universe_uuid} of {@code yb_servers()}, the same on every node
 * (checked on a cluster of three nodes of 2026.1, and on 2025.2). A plan, an
 * apply and the records of earlier runs then match through any node.</li>
 * <li>Expression keys, supported on PostgreSQL, are reported as unsupported
 * until they are checked on YugabyteDB.</li>
 * </ul>
 */
public class YugabytePartitionApplySupport extends PostgresPartitionApplySupport {

	/** The setting that makes YSQL run DDL in the transaction block. */
	public static final String DDL_TRANSACTION_SETTING = "yb_ddl_transaction_block_enabled";

	private static final long POLL_MILLIS = 50;

	/**
	 * Prefix of the system identifier taken from the universe, so that it never
	 * equals the {@code system_identifier} of a node read by an earlier version.
	 */
	public static final String UNIVERSE_PREFIX = "yb-universe:";

	/**
	 * The {@code universe_uuid} of the cluster in place of the
	 * {@code system_identifier} of the node; {@code null} when the cluster does not
	 * give exactly one.
	 */
	@Override
	public DatabaseIdentity identify(Connection connection) {
		DatabaseIdentity node = super.identify(connection);
		String universe = queryQuietly(connection,
				"SELECT CASE WHEN count(DISTINCT universe_uuid) = 1 THEN min(universe_uuid::text) END FROM yb_servers()");
		return new DatabaseIdentity(universe == null ? null : UNIVERSE_PREFIX + universe, node.databaseId(),
				node.databaseName());
	}

	/** Expression keys are not checked on YugabyteDB yet. */
	@Override
	public PartitionKey resolveKey(Connection connection, String schemaName, String tableName) {
		throw new PartitionKey.UnsupportedKeyException(
				"partition maintenance does not support expression keys on YugabyteDB until they are checked");
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		String value;
		try (PreparedStatement statement = connection.prepareStatement("SELECT current_setting(?, true)")) {
			statement.setString(1, DDL_TRANSACTION_SETTING);
			try (ResultSet rs = statement.executeQuery()) {
				value = rs.next() ? rs.getString(1) : null;
			}
		}
		if ("on".equalsIgnoreCase(value)) {
			return null;
		}
		return "YugabyteDB runs DDL in the transaction of the apply only when " + DDL_TRANSACTION_SETTING
				+ " is on (it is " + (value == null ? "not available in this version" : value)
				+ "); start the tablet servers with ysql_yb_ddl_transaction_block_enabled=true (YugabyteDB 2025.1 or later)";
	}

	/**
	 * Tries the run lock until it is taken or {@code wait} has passed, because a
	 * waiting lock of YugabyteDB does not end at {@code lock_timeout}.
	 */
	@Override
	public boolean lock(Connection connection, ParentTableIdentity parent, Duration wait) throws SQLException {
		long deadline = System.nanoTime() + wait.toNanos();
		while (true) {
			if (tryLock(connection, parent)) {
				return true;
			}
			long remaining = deadline - System.nanoTime();
			if (remaining <= 0) {
				return false;
			}
			try {
				Thread.sleep(Math.min(POLL_MILLIS, Math.max(1, remaining / 1_000_000)));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		try {
			super.lockTable(connection, schemaName, tableName);
		} catch (SQLException e) {
			if ("0A000".equals(e.getSQLState())) {
				throw new SQLException("YugabyteDB locks " + schemaName + "." + tableName
						+ " for an archive or a drop only with table-level locks; start the masters and the tablet servers with enable_object_locking_for_table_locks=true: "
						+ e.getMessage(), e.getSQLState(), e);
			}
			throw e;
		}
	}

	/**
	 * A lock wait of YugabyteDB ends with SQLSTATE {@code XX000} and a
	 * {@code Timed out waiting} message instead of {@code 55P03}.
	 */
	@Override
	public FailureKind classify(SQLException e) {
		if ("XX000".equals(e.getSQLState())) {
			String message = e.getMessage();
			return message != null && message.contains("Timed out waiting") ? FailureKind.LOCK_TIMEOUT
					: FailureKind.OTHER;
		}
		return super.classify(e);
	}
}
