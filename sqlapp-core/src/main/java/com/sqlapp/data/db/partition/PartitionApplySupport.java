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
 * {@link com.sqlapp.data.db.dialect.Dialect#createPartitionApplySupport()}. The
 * SQL of these operations stays in the dialect.
 */
public interface PartitionApplySupport {

	/**
	 * @param connection connection
	 * @return identity of the database; parts that cannot be read are {@code null}
	 */
	DatabaseIdentity identify(Connection connection);

	/**
	 * Called on the connection of an apply after each of its transactions ended,
	 * by commit or rollback. A database whose run locks belong to the session
	 * rather than to the transaction (MySQL named locks) releases them here.
	 *
	 * @param connection connection of the apply
	 * @throws SQLException when the database cannot be reached
	 */
	default void transactionEnded(Connection connection) throws SQLException {
	}

	/**
	 * Called once at the end of an apply on its connection, when the connection
	 * is still in use. A database whose {@link #setTimeouts} changes the session
	 * rather than the transaction puts the settings back here.
	 *
	 * @param connection connection of the apply
	 * @throws SQLException when the database cannot be reached
	 */
	default void runEnded(Connection connection) throws SQLException {
	}

	/**
	 * Checks, once at the start of an apply, that this database can be changed
	 * safely, for example that a product built on another database runs DDL in a
	 * transaction. A problem stops every change of the run; a plan is still made.
	 * The connection is not in auto commit.
	 *
	 * @param connection connection
	 * @return why nothing can be changed, or {@code null} when the database can be
	 *         changed
	 */
	default String applyProblem(Connection connection) throws SQLException {
		return null;
	}

	/**
	 * @return the table, or {@code null} when it does not exist
	 */
	ParentTableIdentity resolveParent(Connection connection, String schemaName, String tableName) throws SQLException;

	/**
	 * Sets the time limits of the current transaction. The connection is not in
	 * auto commit.
	 *
	 * @param lockTimeout      longest wait for one lock
	 * @param statementTimeout longest time of one statement
	 */
	void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) throws SQLException;

	/**
	 * The JDBC query timeout for the statements that create partitions, for a
	 * database whose session setting does not limit DDL.
	 *
	 * @param statementTimeout longest time of one statement, or {@code null}
	 * @return whole seconds for {@link java.sql.Statement#setQueryTimeout(int)}, or
	 *         {@code 0} when {@link #setTimeouts} already limits the statements
	 */
	default int queryTimeoutSeconds(Duration statementTimeout) {
		return 0;
	}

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
	 * Checks, for the user of the connection, the permissions to add partitions to
	 * the table in the schema.
	 */
	PermissionCheck checkPermissions(Connection connection, ParentTableIdentity parent, String partitionSchemaName)
			throws SQLException;

	/**
	 * Checks, for the user of the connection, the permissions to detach partitions
	 * in the schema from the table.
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
	 *         {@code schema.name}; empty where the database has no pending detach
	 */
	default List<String> pendingDetaches(Connection connection, ParentTableIdentity parent) throws SQLException {
		return List.of();
	}

	/**
	 * Takes the run lock of the table for the session, without waiting. It is the
	 * same lock as {@link #tryLock}, held until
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
	 * Runs the SQL of a detach outside a transaction, for {@link PartitionApplier}.
	 * A database whose detach takes several statements that commit one by one can
	 * check the state between them, and skip the statements that an interrupted
	 * run already finished. Each statement that ran is added to {@code executed}.
	 *
	 * @param parent   the partitioned table
	 * @param detach   the planned detach or finish of a pending detach
	 * @param executed the statements that ran, in order
	 * @throws SQLException when a statement fails or the state does not allow the
	 *                      next statement
	 */
	default void executeDetach(Connection connection, ParentTableIdentity parent, PlannedPartition detach,
			List<String> executed) throws SQLException {
		for (com.sqlapp.data.db.sql.SqlOperation operation : detach.sql()) {
			try (java.sql.Statement statement = connection.createStatement()) {
				statement.execute(operation.getSqlText());
			}
			executed.add(operation.getSqlText());
		}
	}

	/**
	 * Reads tables by their identifiers, in one read.
	 *
	 * @param ids identifiers of tables (PostgreSQL OIDs)
	 * @return the tables that exist, by identifier; a missing table is left out
	 */
	default Map<Long, TableState> tablesById(Connection connection, java.util.Collection<Long> ids)
			throws SQLException {
		throw new UnsupportedOperationException("Reading tables by identifier is not supported");
	}

	/**
	 * Checks whether a table can be moved to a schema: the schema exists and no
	 * name that the move takes along, of the table, its indexes, its owned
	 * sequences or its row type, is used there.
	 *
	 * @param tableId    identifier of the table
	 * @param schemaName schema to move it to
	 * @return the result
	 */
	default ArchiveCheck checkArchive(Connection connection, long tableId, String schemaName) throws SQLException {
		throw new UnsupportedOperationException("Archiving a table is not supported");
	}

	/**
	 * Reads what decides whether rows can be moved out of a default partition, in
	 * one read. See {@code docs/development/partition-default-rows.md}.
	 *
	 * @param parentSchemaName schema of the partitioned table
	 * @param parentName       partitioned table
	 * @param schemaName       schema of the default partition
	 * @param name             default partition
	 * @return the facts
	 */
	default DefaultPartitionRows.Facts readDefaultPartition(Connection connection, String parentSchemaName,
			String parentName, String schemaName, String name) throws SQLException {
		throw new UnsupportedOperationException("Moving rows out of a default partition is not supported");
	}

	/**
	 * Resolves a partition key that is an expression. See
	 * {@code docs/development/partition-expression-keys.md}.
	 *
	 * @param schemaName schema of the partitioned table
	 * @param tableName  partitioned table
	 * @return the resolved key
	 * @throws PartitionKey.UnsupportedKeyException when the key is not supported,
	 *                                              with the reason
	 */
	default PartitionKey resolveKey(Connection connection, String schemaName, String tableName)
			throws SQLException {
		throw new PartitionKey.UnsupportedKeyException(
				"partition maintenance does not support expression keys on this database");
	}

	/**
	 * Computes the key of each value with the database, for a key whose
	 * {@link PartitionKey#databaseBounds()} is true.
	 *
	 * @param key    resolved key
	 * @param values values of the column
	 * @return the key of each value, in order
	 */
	default List<Instant> truncate(Connection connection, PartitionKey key, List<Instant> values)
			throws SQLException {
		throw new UnsupportedOperationException("Computing partition key values is not supported");
	}

	/**
	 * Locks a table against every other use until the transaction ends, waiting
	 * at most the lock timeout. Unlike the run lock, it stops other programs.
	 */
	default void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		throw new UnsupportedOperationException("Locking a table is not supported");
	}

	/**
	 * Checks, for the user of the connection, the permissions to move a detached
	 * table to the archive schema or to drop it: the privileges of the table owner
	 * and USAGE on its schema, and for a move CREATE on the archive schema.
	 *
	 * @param tableId          identifier of the table
	 * @param archiveSchemaName archive schema for a move, or {@code null} for a drop
	 */
	default PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "Permissions cannot be checked");
	}

	/**
	 * A table read by its identifier.
	 *
	 * @param id         identifier
	 * @param schemaName schema
	 * @param name       name
	 * @param ordinary   {@code true} for an ordinary table, not a partitioned,
	 *                   foreign or other table
	 * @param partition  {@code true} when it is a partition
	 * @param inheritance {@code true} when it has an inheritance parent or children
	 */
	record TableState(long id, String schemaName, String name, boolean ordinary, boolean partition,
			boolean inheritance) {
		/**
		 * @return {@code true} when it is an ordinary table on its own
		 */
		public boolean isStandalone() {
			return ordinary && !partition && !inheritance;
		}
	}

	/**
	 * Result of {@link PartitionApplySupport#checkArchive}.
	 *
	 * @param schemaExists {@code true} when the archive schema exists
	 * @param conflicts    names used in the archive schema that the move would
	 *                     take along, such as {@code relation idx_a} or
	 *                     {@code type events_p202601}
	 */
	record ArchiveCheck(boolean schemaExists, List<String> conflicts) {
		public ArchiveCheck {
			conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
		}

		public boolean isClear() {
			return schemaExists && conflicts.isEmpty();
		}
	}

	/**
	 * @param e error of an operation
	 * @return kind of the failure
	 */
	FailureKind classify(SQLException e);

	/**
	 * A table as a partition of a partitioned table.
	 *
	 * @param id   identifier of the table (PostgreSQL OID), or {@code null} when it
	 *             does not exist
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
			 * A partition of the table that is not an ordinary table, such as a partitioned
			 * or a foreign table; it is not detached automatically.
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
