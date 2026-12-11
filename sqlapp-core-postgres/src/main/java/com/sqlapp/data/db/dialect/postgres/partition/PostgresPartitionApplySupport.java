package com.sqlapp.data.db.dialect.postgres.partition;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplySupport;

/**
 * PostgreSQL operations of applying partition maintenance.
 * <ul>
 * <li>Run lock: {@code pg_try_advisory_xact_lock(int, int)} with
 * {@link #LOCK_KEY} and the OID of the partitioned table. It only keeps sqlapp
 * runs apart; it does not stop other programs.</li>
 * <li>Timeouts: {@code lock_timeout} and {@code statement_timeout} set for the
 * transaction.</li>
 * <li>Permissions: {@code pg_has_role(current_user, relowner, 'USAGE')} for the
 * owner of the table, which needs the privileges of the owner without
 * {@code SET ROLE}, and {@code has_schema_privilege(schema OID, 'CREATE')} to
 * create partitions or {@code 'USAGE'} to detach them.</li>
 * <li>Clock: {@code clock_timestamp()}, the time the statement runs.</li>
 * <li>Concurrent detach: the same run lock taken for the session with
 * {@code pg_try_advisory_lock(int, int)}, the timeouts set for the session and
 * put back afterwards, and pending detaches read from
 * {@code pg_inherits.inhdetachpending} (PostgreSQL 14 or later).</li>
 * <li>Identity: {@code system_identifier} of {@code pg_control_system()}, the
 * database OID and the database name.</li>
 * </ul>
 * A read that may fail, such as {@code pg_control_system()} without the
 * privilege, runs in a savepoint so that it does not end the transaction.
 */
public class PostgresPartitionApplySupport implements PartitionApplySupport {

	/**
	 * First key of the run lock, reserved for sqlapp partition maintenance
	 * ("SQLP").
	 */
	public static final int LOCK_KEY = 0x53514C50;

	private static final long MAX_OID = 0xFFFFFFFFL;

	/**
	 * Converts an OID, an unsigned 32 bit number, to the signed key of an advisory
	 * lock, one to one.
	 *
	 * @param oid OID
	 * @return the key
	 * @throws IllegalArgumentException when the value is not an OID
	 */
	public static int lockKey(long oid) {
		if (oid < 0 || oid > MAX_OID) {
			throw new IllegalArgumentException("Not an OID: " + oid);
		}
		return (int) oid;
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		String systemIdentifier = queryQuietly(connection, "SELECT system_identifier::text FROM pg_control_system()");
		String databaseId = queryQuietly(connection,
				"SELECT oid::text FROM pg_database WHERE datname = current_database()");
		String databaseName = queryQuietly(connection, "SELECT current_database()");
		return new DatabaseIdentity(systemIdentifier, databaseId, databaseName);
	}

	@Override
	public ParentTableIdentity resolveParent(Connection connection, String schemaName, String tableName)
			throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT c.oid FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
						+ "WHERE n.nspname = ? AND c.relname = ? AND c.relkind = 'p'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				return new ParentTableIdentity(rs.getLong(1), schemaName, tableName);
			}
		}
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		setLocal(connection, "lock_timeout", lockTimeout);
		setLocal(connection, "statement_timeout", statementTimeout);
	}

	/**
	 * @param value positive time
	 * @return the time in whole milliseconds, rounded up, so that a positive time
	 *         never becomes 0, which PostgreSQL reads as no limit
	 */
	static long millis(Duration value) {
		if (value.isNegative() || value.isZero()) {
			throw new IllegalArgumentException("A time limit must be positive: " + value);
		}
		long millis = value.toMillis();
		return value.minusMillis(millis).isZero() ? millis : millis + 1;
	}

	private static void setLocal(Connection connection, String name, Duration value) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT set_config(?, ?, true)")) {
			statement.setString(1, name);
			statement.setString(2, millis(value) + "ms");
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
			}
		}
	}

	@Override
	public boolean tryLockSession(Connection connection, ParentTableIdentity parent) throws SQLException {
		return lockFunction(connection, "pg_try_advisory_lock", parent);
	}

	@Override
	public boolean unlockSession(Connection connection, ParentTableIdentity parent) throws SQLException {
		return lockFunction(connection, "pg_advisory_unlock", parent);
	}

	private static boolean lockFunction(Connection connection, String function, ParentTableIdentity parent)
			throws SQLException {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT pg_catalog." + function + "(?, ?)")) {
			statement.setInt(1, LOCK_KEY);
			statement.setInt(2, lockKey(parent.id()));
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getBoolean(1);
			}
		}
	}

	/** Settings that {@link #setSessionTimeouts} changes. */
	static final List<String> SESSION_SETTINGS = List.of("lock_timeout", "statement_timeout");

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> saved = new LinkedHashMap<>();
		for (String name : SESSION_SETTINGS) {
			saved.put(name, currentSetting(connection, name));
		}
		setConfig(connection, "lock_timeout", millis(lockTimeout) + "ms", false);
		setConfig(connection, "statement_timeout", millis(statementTimeout) + "ms", false);
		return saved;
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		for (Map.Entry<String, String> setting : settings.entrySet()) {
			setConfig(connection, setting.getKey(), setting.getValue(), false);
		}
		for (Map.Entry<String, String> setting : settings.entrySet()) {
			if (!Objects.equals(setting.getValue(), currentSetting(connection, setting.getKey()))) {
				return false;
			}
		}
		return true;
	}

	private static String currentSetting(Connection connection, String name) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog.current_setting(?)")) {
			statement.setString(1, name);
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
				return rs.getString(1);
			}
		}
	}

	private static void setConfig(Connection connection, String name, String value, boolean local)
			throws SQLException {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT pg_catalog.set_config(?, ?, " + local + ")")) {
			statement.setString(1, name);
			statement.setString(2, value);
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
			}
		}
	}

	@Override
	public List<String> pendingDetaches(Connection connection, ParentTableIdentity parent) throws SQLException {
		if (connection.getMetaData().getDatabaseMajorVersion() < 14) {
			return List.of();
		}
		List<String> result = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement("SELECT n.nspname, c.relname "
				+ "FROM pg_catalog.pg_inherits i JOIN pg_catalog.pg_class c ON c.oid = i.inhrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "WHERE i.inhparent = ? AND i.inhdetachpending ORDER BY n.nspname, c.relname")) {
			statement.setLong(1, parent.id());
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					result.add(rs.getString(1) + "." + rs.getString(2));
				}
			}
		}
		return result;
	}

	@Override
	public boolean tryLock(Connection connection, ParentTableIdentity parent) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_try_advisory_xact_lock(?, ?)")) {
			statement.setInt(1, LOCK_KEY);
			statement.setInt(2, lockKey(parent.id()));
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getBoolean(1);
			}
		}
	}

	/**
	 * Waits for the run lock with {@code lock_timeout} set to {@code wait}, then
	 * puts {@code lock_timeout} back. The wait setting is made inside a savepoint,
	 * so that rolling back to it after a timeout also puts {@code lock_timeout}
	 * back.
	 */
	@Override
	public boolean lock(Connection connection, ParentTableIdentity parent, Duration wait) throws SQLException {
		String previous = query(connection, "SELECT current_setting('lock_timeout')");
		Savepoint savepoint = connection.getAutoCommit() ? null : connection.setSavepoint();
		setLocal(connection, "lock_timeout", wait);
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_xact_lock(?, ?)")) {
			statement.setInt(1, LOCK_KEY);
			statement.setInt(2, lockKey(parent.id()));
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
			}
			if (savepoint != null) {
				connection.releaseSavepoint(savepoint);
			}
		} catch (SQLException e) {
			if ("55P03".equals(e.getSQLState()) && savepoint != null) {
				connection.rollback(savepoint);
				return false;
			}
			throw e;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT set_config('lock_timeout', ?, true)")) {
			statement.setString(1, previous);
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
			}
		}
		return true;
	}

	@Override
	public PermissionCheck checkPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		return checkPermissions(connection, parent, partitionSchemaName, "CREATE");
	}

	/**
	 * The owner of the partitioned table may detach its partitions without owning
	 * them; the schema of a partition needs {@code USAGE} for its name to be found.
	 */
	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		return checkPermissions(connection, parent, partitionSchemaName, "USAGE");
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog.clock_timestamp()");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, OffsetDateTime.class).toInstant();
		}
	}

	@Override
	public PartitionState partitionState(Connection connection, ParentTableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		boolean pending = connection.getMetaData().getDatabaseMajorVersion() >= 14;
		try (PreparedStatement statement = connection.prepareStatement("SELECT c.oid, c.relispartition, c.relkind, "
				+ "(SELECT i.inhparent FROM pg_catalog.pg_inherits i WHERE i.inhrelid = c.oid), "
				+ (pending ? "(SELECT i.inhdetachpending FROM pg_catalog.pg_inherits i WHERE i.inhrelid = c.oid) "
						: "false ")
				+ "FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "WHERE n.nspname = ? AND c.relname = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					return PartitionState.missing();
				}
				long oid = rs.getLong(1);
				boolean partition = rs.getBoolean(2);
				String relkind = rs.getString(3);
				long parentOid = rs.getLong(4);
				boolean hasParent = !rs.wasNull();
				boolean detachPending = rs.getBoolean(5);
				if (!partition || !hasParent) {
					return new PartitionState(oid, PartitionState.Kind.DETACHED);
				}
				if (parentOid != parent.id()) {
					return new PartitionState(oid, PartitionState.Kind.OTHER_PARENT);
				}
				if (detachPending) {
					return new PartitionState(oid, PartitionState.Kind.DETACH_PENDING);
				}
				return new PartitionState(oid,
						"r".equals(relkind) ? PartitionState.Kind.ATTACHED : PartitionState.Kind.NOT_ORDINARY);
			}
		}
	}

	private PermissionCheck checkPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName, String schemaPrivilege) throws SQLException {
		Savepoint savepoint = connection.getAutoCommit() ? null : connection.setSavepoint();
		PermissionCheck result;
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT pg_catalog.pg_has_role(current_user, c.relowner, 'USAGE'), "
						+ "(SELECT pg_catalog.has_schema_privilege(n.oid, '" + schemaPrivilege
						+ "') FROM pg_catalog.pg_namespace n "
						+ "WHERE n.nspname = ?) FROM pg_catalog.pg_class c WHERE c.oid = ?")) {
			statement.setString(1, partitionSchemaName);
			statement.setLong(2, parent.id());
			try (ResultSet rs = statement.executeQuery()) {
				result = permission(rs, parent, partitionSchemaName, schemaPrivilege);
			}
		} catch (SQLException e) {
			if (savepoint != null) {
				connection.rollback(savepoint);
			}
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN,
					"Permissions cannot be checked: " + e.getMessage());
		}
		if (savepoint != null) {
			connection.releaseSavepoint(savepoint);
		}
		return result;
	}

	private static PermissionCheck permission(ResultSet rs, ParentTableIdentity parent, String partitionSchemaName,
			String schemaPrivilege) throws SQLException {
		if (!rs.next()) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN,
					"The table is not found: " + parent.schemaName() + "." + parent.tableName());
		}
		boolean owner = rs.getBoolean(1);
		boolean ownerKnown = !rs.wasNull();
		boolean create = rs.getBoolean(2);
		boolean createKnown = !rs.wasNull();
		if (!ownerKnown || !owner) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"The user does not have the privileges of the owner of " + parent.schemaName() + "."
							+ parent.tableName() + " without SET ROLE");
		}
		if (!createKnown) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"The schema is not found: " + partitionSchemaName);
		}
		if (!create) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"CREATE".equals(schemaPrivilege)
							? "The user cannot create tables in the schema " + partitionSchemaName
							: "The user does not have USAGE on the schema " + partitionSchemaName);
		}
		return PermissionCheck.granted();
	}

	@Override
	public FailureKind classify(SQLException e) {
		String state = e.getSQLState();
		if (state == null) {
			return FailureKind.OTHER;
		}
		if (state.equals("55P03")) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (state.equals("57014")) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (state.startsWith("08") || state.startsWith("57P")) {
			return FailureKind.CONNECTION;
		}
		return FailureKind.DDL_ERROR;
	}

	private static String query(Connection connection, String sql) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet rs = statement.executeQuery()) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	/**
	 * Reads one value, or {@code null} when it cannot be read; the transaction
	 * stays usable.
	 */
	private static String queryQuietly(Connection connection, String sql) {
		Savepoint savepoint = null;
		try {
			savepoint = connection.getAutoCommit() ? null : connection.setSavepoint();
			String value = query(connection, sql);
			if (savepoint != null) {
				connection.releaseSavepoint(savepoint);
			}
			return value;
		} catch (SQLException e) {
			if (savepoint != null) {
				try {
					connection.rollback(savepoint);
				} catch (SQLException ignore) {
					// the connection is lost
				}
			}
			return null;
		}
	}
}
