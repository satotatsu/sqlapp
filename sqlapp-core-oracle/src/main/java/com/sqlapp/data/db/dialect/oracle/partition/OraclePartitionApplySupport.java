/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.partition;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.data.db.partition.PlannedPartition;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;

/**
 * Database operations of applying partition maintenance on Oracle 12.2+ / 18c+.
 * <ul>
 * <li>Identity: {@code SYS_CONTEXT('USERENV', 'DB_UNIQUE_NAME')} and
 * {@code CON_NAME}.</li>
 * <li>Parent identity: {@code ALL_OBJECTS.OBJECT_ID} of the partitioned
 * table.</li>
 * <li>Run lock: uses {@code DBMS_LOCK} when granted; otherwise falls back to an
 * in-JVM cooperative lock keyed by database identity and table name.</li>
 * <li>Timeouts: {@code ALTER SESSION SET DDL_LOCK_TIMEOUT = <seconds>} for DDL
 * lock waits, plus JDBC {@code queryTimeout} for statements.</li>
 * <li>Detach: 3 auto-committing steps ({@code CREATE TABLE ... FOR EXCHANGE},
 * {@code EXCHANGE PARTITION}, {@code DROP PARTITION}) with state checks between
 * steps so interrupted detaches can be finished via {@code FINALIZE}.</li>
 * </ul>
 */
public class OraclePartitionApplySupport implements PartitionApplySupport {

	private static final String LOCK_PREFIX = "SQLAPP_PART_";
	private static final int ORA_RESOURCE_BUSY = 54;
	private static final int ORA_TIMEOUT_WAITING_LOCK = 4021;
	private static final int ORA_RESOURCE_BUSY_WAIT = 30006;
	private static final int ORA_USER_CANCEL = 1013;
	private static final int ORA_EOF_ON_COMM = 3113;
	private static final int ORA_NOT_CONNECTED = 3114;
	private static final int ORA_IO_ERROR = 17002;
	private static final int ORA_CLOSED_CONNECTION = 17008;

	/** Saved session DDL_LOCK_TIMEOUT by connection. */
	private final Map<Connection, Map<String, String>> savedSettings = Collections
			.synchronizedMap(new IdentityHashMap<>());

	/** JDBC query timeout for detach statements by connection. */
	private final Map<Connection, Integer> detachTimeouts = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Active DBMS_LOCK handles (or fallback keys) held per transaction. */
	private final Map<Connection, Set<LockToken>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Active DBMS_LOCK handles (or fallback keys) held for the session. */
	private final Map<Connection, Set<LockToken>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Fallback in-process cooperative locks when DBMS_LOCK is not granted. */
	private static final Set<String> LOCAL_LOCKS = ConcurrentHashMap.newKeySet();

	private record LockToken(String name, String dbmsHandle) {
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(
						"SELECT SYS_CONTEXT('USERENV', 'DB_UNIQUE_NAME'), SYS_CONTEXT('USERENV', 'CON_NAME') FROM DUAL")) {
			if (rs.next()) {
				String db = rs.getString(1);
				String con = rs.getString(2);
				if (db != null && !db.isBlank()) {
					String id = con == null || con.isBlank() ? "oracle:" + db : "oracle:" + db + ":" + con;
					return new DatabaseIdentity(id, db, "oracle");
				}
			}
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
		return DatabaseIdentity.UNKNOWN;
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		int minor = connection.getMetaData().getDatabaseMinorVersion();
		if (major < 12 || (major == 12 && minor < 2)) {
			return "Oracle partition maintenance requires Oracle 12.2 (18c dialect) or later: "
					+ connection.getMetaData().getDatabaseProductVersion();
		}
		return null;
	}

	@Override
	public ParentTableIdentity resolveParent(Connection connection, String schemaName, String tableName)
			throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		String owner = resolveOwner(connection, schemaName);
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT o.OBJECT_ID, o.OWNER, o.OBJECT_NAME FROM ALL_OBJECTS o"
						+ " JOIN ALL_PART_TABLES p ON p.OWNER = o.OWNER AND p.TABLE_NAME = o.OBJECT_NAME"
						+ " WHERE o.OBJECT_TYPE = 'TABLE' AND UPPER(o.OWNER) = UPPER(?) AND UPPER(o.OBJECT_NAME) = UPPER(?)")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				return new ParentTableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3));
			}
		}
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		if (!savedSettings.containsKey(connection)) {
			savedSettings.put(connection, readSessionSettings(connection));
		}
		applyDdlLockTimeout(connection, lockTimeout);
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return statementTimeout == null ? 0 : (int) Math.min(Integer.MAX_VALUE, seconds(statementTimeout));
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> previous = readSessionSettings(connection);
		applyDdlLockTimeout(connection, lockTimeout);
		if (statementTimeout != null) {
			detachTimeouts.put(connection, queryTimeoutSeconds(statementTimeout));
		} else {
			detachTimeouts.remove(connection);
		}
		return previous;
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		detachTimeouts.remove(connection);
		if (settings == null || settings.isEmpty()) {
			return true;
		}
		String ddlLockTimeout = settings.get("DDL_LOCK_TIMEOUT");
		if (ddlLockTimeout != null) {
			int value = Integer.parseInt(ddlLockTimeout);
			try (Statement st = connection.createStatement()) {
				st.execute("ALTER SESSION SET DDL_LOCK_TIMEOUT = " + Math.max(0, Math.min(1_000_000, value)));
			}
		}
		return true;
	}

	@Override
	public void transactionEnded(Connection connection) throws SQLException {
		releaseLocks(connection, heldLocks);
	}

	@Override
	public void runEnded(Connection connection) throws SQLException {
		detachTimeouts.remove(connection);
		Map<String, String> saved = savedSettings.remove(connection);
		if (saved != null) {
			restoreSessionSettings(connection, saved);
		}
		releaseLocks(connection, heldLocks);
		releaseLocks(connection, sessionLocks);
	}

	@Override
	public boolean tryLock(Connection connection, ParentTableIdentity parent) throws SQLException {
		return acquireLock(connection, parent, 0, heldLocks);
	}

	@Override
	public boolean lock(Connection connection, ParentTableIdentity parent, Duration wait) throws SQLException {
		int waitSeconds = wait == null ? 0 : (int) Math.min(Integer.MAX_VALUE, seconds(wait));
		return acquireLock(connection, parent, waitSeconds, heldLocks);
	}

	@Override
	public boolean tryLockSession(Connection connection, ParentTableIdentity parent) throws SQLException {
		return acquireLock(connection, parent, 0, sessionLocks);
	}

	@Override
	public boolean unlockSession(Connection connection, ParentTableIdentity parent) throws SQLException {
		String key = lockKey(connection, parent);
		Set<LockToken> tokens = sessionLocks.get(connection);
		if (tokens == null) {
			return false;
		}
		LockToken found = null;
		synchronized (tokens) {
			for (LockToken token : tokens) {
				if (token.name().equals(key)) {
					found = token;
					break;
				}
			}
			if (found != null) {
				tokens.remove(found);
			}
		}
		if (found == null) {
			return false;
		}
		releaseToken(connection, found);
		return true;
	}

	@Override
	public PermissionCheck checkPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		return checkTablePrivilege(connection, parent.schemaName(), "ALTER ANY TABLE");
	}

	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		PermissionCheck alter = checkTablePrivilege(connection, parent.schemaName(), "ALTER ANY TABLE");
		if (alter.result() != PermissionCheck.Result.GRANTED) {
			return alter;
		}
		return checkTablePrivilege(connection, partitionSchemaName != null ? partitionSchemaName : parent.schemaName(),
				"CREATE ANY TABLE");
	}

	@Override
	public PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		if (archiveSchemaName != null) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"Oracle does not support moving tables across schemas");
		}
		Map<Long, TableState> states = tablesById(connection, List.of(tableId));
		TableState state = states.get(tableId);
		if (state == null) {
			return PermissionCheck.granted();
		}
		return checkTablePrivilege(connection, state.schemaName(), "DROP ANY TABLE");
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT SYSTIMESTAMP FROM DUAL")) {
			if (rs.next()) {
				try {
					OffsetDateTime odt = rs.getObject(1, OffsetDateTime.class);
					if (odt != null) {
						return odt.toInstant();
					}
				} catch (SQLException | AbstractMethodError ignored) {
				}
				return rs.getTimestamp(1).toInstant();
			}
		}
		throw new SQLException("SELECT SYSTIMESTAMP FROM DUAL returned no rows");
	}

	@Override
	public PartitionState partitionState(Connection connection, ParentTableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		String owner = schemaName != null ? schemaName : parent.schemaName();
		Long partitionSegmentId = findPartitionSegmentId(connection, parent.schemaName(), parent.tableName(),
				tableName);
		boolean partitionExists = partitionExists(connection, parent.schemaName(), parent.tableName(), tableName);
		boolean tableExists = standaloneTableExists(connection, owner, tableName);
		Long tableSegmentId = tableExists ? findStandaloneTableSegmentId(connection, owner, tableName) : null;
		if (partitionExists && tableExists) {
			return new PartitionState(tableSegmentId != null ? tableSegmentId : partitionSegmentId,
					PartitionState.Kind.DETACH_PENDING);
		}
		if (partitionExists) {
			return new PartitionState(partitionSegmentId, PartitionState.Kind.ATTACHED);
		}
		if (tableExists) {
			return new PartitionState(tableSegmentId, PartitionState.Kind.DETACHED);
		}
		return PartitionState.missing();
	}

	@Override
	public List<String> pendingDetaches(Connection connection, ParentTableIdentity parent) throws SQLException {
		List<String> pending = new ArrayList<>();
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT p.TABLE_OWNER, p.PARTITION_NAME FROM ALL_TAB_PARTITIONS p"
						+ " JOIN ALL_TABLES t ON t.OWNER = p.TABLE_OWNER AND t.TABLE_NAME = p.PARTITION_NAME"
						+ " WHERE UPPER(p.TABLE_OWNER) = UPPER(?) AND UPPER(p.TABLE_NAME) = UPPER(?)"
						+ " ORDER BY p.PARTITION_POSITION")) {
			ps.setString(1, parent.schemaName());
			ps.setString(2, parent.tableName());
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					pending.add(rs.getString(1) + "." + rs.getString(2));
				}
			}
		}
		return pending;
	}

	@Override
	public void executeDetach(Connection connection, ParentTableIdentity parent, PlannedPartition detach,
			List<String> executed) throws SQLException {
		String owner = detach.schemaName() != null ? detach.schemaName() : parent.schemaName();
		String partName = detach.name();
		Integer timeout = detachTimeouts.get(connection);
		for (SqlOperation op : detach.sql()) {
			if (op.getSqlType() == SqlType.CREATE) {
				if (standaloneTableExists(connection, owner, partName)) {
					continue;
				}
			} else if (op.getSqlType() == SqlType.DETACH_PARTITION) {
				if (!partitionExists(connection, parent.schemaName(), parent.tableName(), partName)) {
					continue;
				}
				if (hasRows(connection, owner, partName, null)) {
					// Standalone table already holds rows from an earlier completed EXCHANGE.
					if (hasRows(connection, parent.schemaName(), parent.tableName(), partName)) {
						throw new SQLException("Both partition " + partName + " and standalone table " + owner + "."
								+ partName + " contain rows; manual reconciliation is required");
					}
					continue;
				}
			} else if (op.getSqlType() == SqlType.DROP_PARTITION) {
				if (!partitionExists(connection, parent.schemaName(), parent.tableName(), partName)) {
					continue;
				}
			}
			try (Statement st = connection.createStatement()) {
				if (timeout != null && timeout > 0) {
					st.setQueryTimeout(timeout);
				}
				st.execute(op.getSqlText());
			}
			executed.add(op.getSqlText());
		}
	}

	@Override
	public Map<Long, TableState> tablesById(Connection connection, Collection<Long> ids) throws SQLException {
		if (ids == null || ids.isEmpty()) {
			return Map.of();
		}
		List<Long> idList = new ArrayList<>(new LinkedHashSet<>(ids));
		Map<Long, TableState> result = new HashMap<>();
		String placeholders = String.join(",", Collections.nCopies(idList.size(), "?"));
		String sql = "SELECT NVL(o.DATA_OBJECT_ID, o.OBJECT_ID), o.OWNER, o.OBJECT_NAME, t.PARTITIONED FROM ALL_OBJECTS o"
				+ " JOIN ALL_TABLES t ON t.OWNER = o.OWNER AND t.TABLE_NAME = o.OBJECT_NAME"
				+ " WHERE o.OBJECT_TYPE = 'TABLE' AND NVL(o.DATA_OBJECT_ID, o.OBJECT_ID) IN (" + placeholders + ")";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			for (int i = 0; i < idList.size(); i++) {
				ps.setLong(i + 1, idList.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					long id = rs.getLong(1);
					String owner = rs.getString(2);
					String name = rs.getString(3);
					boolean partitioned = "YES".equalsIgnoreCase(rs.getString(4));
					result.put(id, new TableState(id, owner, name, !partitioned, false, false));
				}
			}
		}
		return result;
	}

	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		String qualified = schemaName == null ? quote(tableName) : quote(schemaName) + "." + quote(tableName);
		try (Statement st = connection.createStatement()) {
			st.execute("LOCK TABLE " + qualified + " IN EXCLUSIVE MODE");
		}
	}

	@Override
	public FailureKind classify(SQLException e) {
		if (e == null) {
			return FailureKind.OTHER;
		}
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof SQLTransientConnectionException || t instanceof SQLNonTransientConnectionException) {
				return FailureKind.CONNECTION;
			}
			if (t instanceof SQLException sqlEx) {
				int code = sqlEx.getErrorCode();
				if (code == ORA_RESOURCE_BUSY || code == ORA_TIMEOUT_WAITING_LOCK || code == ORA_RESOURCE_BUSY_WAIT) {
					return FailureKind.LOCK_TIMEOUT;
				}
				if (code == ORA_USER_CANCEL) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == ORA_EOF_ON_COMM || code == ORA_NOT_CONNECTED || code == ORA_IO_ERROR
						|| code == ORA_CLOSED_CONNECTION) {
					return FailureKind.CONNECTION;
				}
			}
		}
		return FailureKind.DDL_ERROR;
	}

	private boolean acquireLock(Connection connection, ParentTableIdentity parent, int waitSeconds,
			Map<Connection, Set<LockToken>> store) throws SQLException {
		String key = lockKey(connection, parent);
		String dbmsHandle = tryDbmsLock(connection, key, waitSeconds);
		if (dbmsHandle != null) {
			if (dbmsHandle.isEmpty()) {
				return false;
			}
			store.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>()))
					.add(new LockToken(key, dbmsHandle));
			return true;
		}
		// Fallback when DBMS_LOCK is not granted to the current user
		if (!LOCAL_LOCKS.add(key)) {
			return false;
		}
		store.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>()))
				.add(new LockToken(key, null));
		return true;
	}

	/**
	 * Attempts to acquire a DBMS_LOCK. Returns non-empty handle on success, empty
	 * string on lock timeout/contention, or {@code null} if DBMS_LOCK is
	 * unavailable.
	 */
	private static String tryDbmsLock(Connection connection, String key, int waitSeconds) {
		try (CallableStatement cs = connection.prepareCall(
				"DECLARE v_handle VARCHAR2(128); v_res INTEGER; BEGIN" + " DBMS_LOCK.ALLOCATE_UNIQUE(?, v_handle);"
						+ " v_res := DBMS_LOCK.REQUEST(v_handle, DBMS_LOCK.X_MODE, ?, FALSE);"
						+ " ? := v_handle; ? := v_res; END;")) {
			cs.setString(1, key);
			cs.setInt(2, Math.max(0, waitSeconds));
			cs.registerOutParameter(3, Types.VARCHAR);
			cs.registerOutParameter(4, Types.INTEGER);
			cs.execute();
			String handle = cs.getString(3);
			int res = cs.getInt(4);
			if (res == 0 || res == 4) {
				return handle;
			}
			return "";
		} catch (SQLException e) {
			return null;
		}
	}

	private void releaseLocks(Connection connection, Map<Connection, Set<LockToken>> store) {
		Set<LockToken> tokens = store.remove(connection);
		if (tokens == null) {
			return;
		}
		synchronized (tokens) {
			for (LockToken token : tokens) {
				releaseToken(connection, token);
			}
		}
	}

	private static void releaseToken(Connection connection, LockToken token) {
		if (token.dbmsHandle() != null) {
			try (CallableStatement cs = connection.prepareCall("BEGIN ? := DBMS_LOCK.RELEASE(?); END;")) {
				cs.registerOutParameter(1, Types.INTEGER);
				cs.setString(2, token.dbmsHandle());
				cs.execute();
			} catch (SQLException ignored) {
			}
		} else {
			LOCAL_LOCKS.remove(token.name());
		}
	}

	private String lockKey(Connection connection, ParentTableIdentity parent) {
		DatabaseIdentity id = identify(connection);
		String dbId = id.systemIdentifier() != null ? id.systemIdentifier() : "oracle";
		String raw = LOCK_PREFIX + dbId + ":" + parent.schemaName().toUpperCase(Locale.ROOT) + "."
				+ parent.tableName().toUpperCase(Locale.ROOT);
		return raw.length() <= 128 ? raw : raw.substring(0, 128);
	}

	private static PermissionCheck checkTablePrivilege(Connection connection, String owner, String sysPriv)
			throws SQLException {
		String currentUser = queryString(connection, "SELECT USER FROM DUAL");
		if (currentUser != null && owner != null && currentUser.equalsIgnoreCase(owner)) {
			return PermissionCheck.granted();
		}
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT COUNT(*) FROM SESSION_PRIVS WHERE PRIVILEGE = ?")) {
			ps.setString(1, sysPriv);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && rs.getInt(1) > 0) {
					return PermissionCheck.granted();
				}
			}
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, e.getMessage());
		}
		return new PermissionCheck(PermissionCheck.Result.DENIED,
				"User " + currentUser + " does not own schema " + owner + " and lacks " + sysPriv);
	}

	private static boolean partitionExists(Connection connection, String owner, String tableName, String partitionName)
			throws SQLException {
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT 1 FROM ALL_TAB_PARTITIONS WHERE UPPER(TABLE_OWNER) = UPPER(?)"
						+ " AND UPPER(TABLE_NAME) = UPPER(?) AND UPPER(PARTITION_NAME) = UPPER(?)")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			ps.setString(3, partitionName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static boolean standaloneTableExists(Connection connection, String owner, String tableName)
			throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT 1 FROM ALL_TABLES WHERE UPPER(OWNER) = UPPER(?) AND UPPER(TABLE_NAME) = UPPER(?)"
						+ " AND NVL(PARTITIONED, 'NO') = 'NO'")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static Long findPartitionSegmentId(Connection connection, String owner, String tableName,
			String partitionName) throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT NVL(o.DATA_OBJECT_ID, 0) FROM ALL_OBJECTS o WHERE o.OBJECT_TYPE = 'TABLE PARTITION'"
						+ " AND UPPER(o.OWNER) = UPPER(?) AND UPPER(o.OBJECT_NAME) = UPPER(?)"
						+ " AND UPPER(o.SUBOBJECT_NAME) = UPPER(?)")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			ps.setString(3, partitionName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getLong(1) : null;
			}
		}
	}

	private static Long findStandaloneTableSegmentId(Connection connection, String owner, String tableName)
			throws SQLException {
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT NVL(o.DATA_OBJECT_ID, o.OBJECT_ID) FROM ALL_OBJECTS o"
						+ " JOIN ALL_TABLES t ON t.OWNER = o.OWNER AND t.TABLE_NAME = o.OBJECT_NAME"
						+ " WHERE o.OBJECT_TYPE = 'TABLE' AND UPPER(o.OWNER) = UPPER(?)"
						+ " AND UPPER(o.OBJECT_NAME) = UPPER(?) AND NVL(t.PARTITIONED, 'NO') = 'NO'")) {
			ps.setString(1, owner);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getLong(1) : null;
			}
		}
	}

	private static boolean hasRows(Connection connection, String owner, String tableName, String partitionName)
			throws SQLException {
		String qualified = owner == null ? quote(tableName) : quote(owner) + "." + quote(tableName);
		String sql = partitionName == null ? "SELECT 1 FROM " + qualified + " WHERE ROWNUM = 1"
				: "SELECT 1 FROM " + qualified + " PARTITION (" + quote(partitionName) + ") WHERE ROWNUM = 1";
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
			return rs.next();
		}
	}

	private static Map<String, String> readSessionSettings(Connection connection) {
		Map<String, String> map = new LinkedHashMap<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT VALUE FROM V$PARAMETER WHERE NAME = 'ddl_lock_timeout'")) {
			if (rs.next() && rs.getString(1) != null) {
				map.put("DDL_LOCK_TIMEOUT", rs.getString(1));
				return map;
			}
		} catch (SQLException ignored) {
		}
		map.put("DDL_LOCK_TIMEOUT", "0");
		return map;
	}

	private static void applyDdlLockTimeout(Connection connection, Duration lockTimeout) throws SQLException {
		if (lockTimeout == null) {
			return;
		}
		long secs = Math.min(1_000_000L, seconds(lockTimeout));
		try (Statement st = connection.createStatement()) {
			st.execute("ALTER SESSION SET DDL_LOCK_TIMEOUT = " + secs);
		}
	}

	private static String resolveOwner(Connection connection, String schemaName) throws SQLException {
		if (schemaName != null && !schemaName.isBlank()) {
			return schemaName;
		}
		return queryString(connection, "SELECT USER FROM DUAL");
	}

	private static String queryString(Connection connection, String sql) throws SQLException {
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static long seconds(Duration duration) {
		long secs = duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0);
		return Math.max(1, secs);
	}

	private static String quote(String identifier) {
		return "\"" + identifier.replace("\"", "\"\"") + "\"";
	}
}
