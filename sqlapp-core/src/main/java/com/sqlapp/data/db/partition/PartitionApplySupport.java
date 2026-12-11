package com.sqlapp.data.db.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Database operations of applying partition maintenance. Each dialect that
 * supports applying returns an implementation from
 * {@link com.sqlapp.data.db.dialect.Dialect#createPartitionApplySupport()}.
 * The SQL of these operations stays in the dialect.
 */
public interface PartitionApplySupport {

	/**
	 * @param connection connection
	 * @return identity of the database; parts that cannot be read are
	 *         {@code null}
	 */
	DatabaseIdentity identify(Connection connection);

	/**
	 * @return the table, or {@code null} when it does not exist
	 */
	ParentTableIdentity resolveParent(Connection connection, String schemaName, String tableName)
			throws SQLException;

	/**
	 * Sets the time limits of the current transaction. The connection is not in
	 * auto commit.
	 *
	 * @param lockTimeout      longest wait for one lock
	 * @param statementTimeout longest time of one statement
	 */
	void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) throws SQLException;

	/**
	 * Takes the lock that keeps sqlapp runs on the same table apart, for the
	 * current transaction, without waiting. It does not stop other programs.
	 *
	 * @return {@code false} when another run holds it
	 */
	boolean tryLock(Connection connection, ParentTableIdentity parent) throws SQLException;

	/**
	 * Takes the same lock as {@link #tryLock}, waiting at most {@code wait}.
	 *
	 * @return {@code false} when it was not taken in time
	 */
	boolean lock(Connection connection, ParentTableIdentity parent, Duration wait) throws SQLException;

	/**
	 * Checks, for the user of the connection, the permissions to add partitions
	 * to the table in the schema.
	 */
	PermissionCheck checkPermissions(Connection connection, ParentTableIdentity parent, String partitionSchemaName)
			throws SQLException;

	/**
	 * Checks, for the user of the connection, the permissions to detach
	 * partitions in the schema from the table.
	 */
	PermissionCheck checkDetachPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException;

	/**
	 * @return the clock of the database when the statement runs, not when the
	 *         transaction started
	 */
	Instant currentTime(Connection connection) throws SQLException;

	/**
	 * @return the state of a table as a partition of {@code parent}
	 */
	PartitionState partitionState(Connection connection, ParentTableIdentity parent, String schemaName,
			String tableName) throws SQLException;

	/**
	 * @return names of the partitions of {@code parent} with a detach pending, as
	 *         {@code schema.name}; empty where the database has no pending
	 *         detach
	 */
	default List<String> pendingDetaches(Connection connection, ParentTableIdentity parent) throws SQLException {
		return List.of();
	}

	/**
	 * Takes the run lock of the table for the session, without waiting. It is
	 * the same lock as {@link #tryLock}, held until
	 * {@link #unlockSession(Connection, ParentTableIdentity)}, so that it lasts
	 * over the transactions of a concurrent detach.
	 */
	default boolean tryLockSession(Connection connection, ParentTableIdentity parent) throws SQLException {
		throw new UnsupportedOperationException("A session run lock is not supported");
	}

	/**
	 * @return {@code true} when the session lock was held and is released
	 */
	default boolean unlockSession(Connection connection, ParentTableIdentity parent) throws SQLException {
		throw new UnsupportedOperationException("A session run lock is not supported");
	}

	/**
	 * Sets the timeouts for the session, outside a transaction.
	 *
	 * @return the settings before, to give to
	 *         {@link #restoreSessionSettings(Connection, Map)}
	 */
	default Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		throw new UnsupportedOperationException("Session timeouts are not supported");
	}

	/**
	 * Puts session settings back and reads them again.
	 *
	 * @return {@code true} when every setting is back
	 */
	default boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		throw new UnsupportedOperationException("Session timeouts are not supported");
	}

	/**
	 * @param e error of an operation
	 * @return kind of the failure
	 */
	FailureKind classify(SQLException e);

	/**
	 * A table as a partition of a partitioned table.
	 *
	 * @param id   identifier of the table (PostgreSQL OID), or {@code null} when
	 *             it does not exist
	 * @param kind state
	 */
	record PartitionState(Long id, Kind kind) {

		/** State of a table as a partition. */
		public enum Kind {
			/** A partition of the table. */
			ATTACHED,
			/** A partition of the table with a detach pending. */
			DETACH_PENDING,
			/**
			 * A partition of the table that is not an ordinary table, such as a
			 * partitioned or a foreign table; it is not detached automatically.
			 */
			NOT_ORDINARY,
			/** An ordinary table, not a partition. */
			DETACHED,
			/** A partition of another table. */
			OTHER_PARENT,
			/** No such table. */
			MISSING
		}

		public static PartitionState missing() {
			return new PartitionState(null, Kind.MISSING);
		}
	}

	/** Result of a permission check. */
	record PermissionCheck(Result result, String message) {

		/** Permission state. */
		public enum Result {
			GRANTED, DENIED, UNKNOWN
		}

		public static PermissionCheck granted() {
			return new PermissionCheck(Result.GRANTED, null);
		}
	}

	/** Kind of a failure. */
	enum FailureKind {
		/** A lock was not taken within the lock timeout. */
		LOCK_TIMEOUT,
		/** A statement ran longer than the statement timeout. */
		STATEMENT_TIMEOUT,
		/** The database rejected the DDL. */
		DDL_ERROR,
		/** The connection failed. */
		CONNECTION,
		/** Another error. */
		OTHER
	}
}
