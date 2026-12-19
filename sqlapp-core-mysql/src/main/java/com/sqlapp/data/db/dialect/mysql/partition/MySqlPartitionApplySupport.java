/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.partition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Table;

/**
 * Database operations of partition maintenance on MySQL 8.0 and later. See
 * {@code docs/development/partition-mysql.md}.
 * <ul>
 * <li>Run lock: a named lock ({@code GET_LOCK}). It belongs to the session, so
 * it is released when each transaction of the apply ends, and a lost connection
 * releases it.</li>
 * <li>Timeouts: {@code lock_wait_timeout} in whole seconds, rounded up, and
 * {@code max_execution_time} for queries; they are session settings, put back
 * at the end of the apply. MySQL has no statement timeout for DDL.</li>
 * <li>Identity: {@code @@server_uuid}, or the group of a Group Replication
 * member.</li>
 * <li>Parent identity: the database and table name (id 0). No id of a
 * partitioned table survives its maintenance: InnoDB gives each partition its
 * own {@code TABLE_ID}, and the partitions are added, split and dropped.</li>
 * <li>Partitions and detached tables: the InnoDB {@code TABLE_ID} of the
 * partition. {@code EXCHANGE PARTITION} swaps the ids, so the detached table
 * keeps the id of the partition, and {@code RENAME TABLE} keeps it too (checked
 * on 8.4). Reading {@code INNODB_TABLES} needs the {@code PROCESS} privilege,
 * so expiry needs it.</li>
 * </ul>
 */
public class MySqlPartitionApplySupport implements PartitionApplySupport {

	/** Prefix of the named locks; MySQL lock names have at most 64 characters. */
	static final String LOCK_PREFIX = "sqlapp:partition:";

	/**
	 * Session settings changed by {@link #setTimeouts}, by connection, to put back.
	 */
	private final Map<Connection, Map<String, String>> savedSettings = Collections
			.synchronizedMap(new IdentityHashMap<>());

	/** Named locks taken for the current transaction, by connection. */
	private final Map<Connection, Set<String>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * Named locks taken for the session, by connection, released by
	 * {@link #unlockSession}.
	 */
	private final Map<Connection, Set<String>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Connections that hold {@code LOCK TABLES} until the transaction ends. */
	private final Set<Connection> tableLocks = Collections
			.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));

	/**
	 * JDBC query timeout of the statements of a detach, by connection, from
	 * {@link #setSessionTimeouts}.
	 */
	private final Map<Connection, Integer> detachTimeouts = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * {@code ER_SPECIFIC_ACCESS_DENIED_ERROR}: a privilege such as PROCESS is
	 * missing.
	 */
	static final int ER_SPECIFIC_ACCESS_DENIED = 1227;

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try {
			String group = groupName(connection);
			if (group != null) {
				return new DatabaseIdentity("mysql-group:" + group, group, "mysql");
			}
			String uuid = queryString(connection, "SELECT @@server_uuid");
			return uuid == null ? DatabaseIdentity.UNKNOWN
					: new DatabaseIdentity("mysql-server:" + uuid, uuid, "mysql");
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	/**
	 * @return the group name when the server is an online member of a Group
	 *         Replication group, otherwise {@code null}
	 */
	private static String groupName(Connection connection) {
		try {
			Integer members = queryInt(connection, "SELECT COUNT(*) FROM performance_schema.replication_group_members "
					+ "WHERE MEMBER_ID = @@server_uuid AND MEMBER_STATE = 'ONLINE'");
			if (members == null || members == 0) {
				return null;
			}
			String name = queryString(connection, "SELECT @@group_replication_group_name");
			return name == null || name.isEmpty() ? null : name;
		} catch (SQLException e) {
			return null;
		}
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		if (major < 8) {
			return "Partition maintenance needs MySQL 8.0 or later (atomic DDL): "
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
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COUNT(*) FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? "
						+ "AND PARTITION_NAME IS NOT NULL")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next() || rs.getLong(1) == 0) {
					return null;
				}
			}
		}
		// no id of a partitioned table lasts: see the class comment
		return new ParentTableIdentity(0, schemaName, tableName);
	}

	/**
	 * @return the name as InnoDB writes it in {@code INNODB_TABLES.NAME}: letters,
	 *         digits and underscores as they are, other characters as {@code @} and
	 *         four hexadecimal digits
	 */
	static String innodbName(String name) {
		StringBuilder builder = new StringBuilder();
		name.codePoints().forEach(c -> {
			if (c < 128 && (Character.isLetterOrDigit(c) || c == '_')) {
				builder.appendCodePoint(c);
			} else {
				builder.append('@').append(String.format("%04x", c));
			}
		});
		return builder.toString();
	}

	private static String like(String text) {
		return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		if (!savedSettings.containsKey(connection)) {
			Map<String, String> saved = new LinkedHashMap<>();
			saved.put("lock_wait_timeout", queryString(connection, "SELECT @@SESSION.lock_wait_timeout"));
			saved.put("max_execution_time", queryString(connection, "SELECT @@SESSION.max_execution_time"));
			savedSettings.put(connection, saved);
		}
		try (Statement statement = connection.createStatement()) {
			if (lockTimeout != null) {
				statement.execute("SET SESSION lock_wait_timeout = " + seconds(lockTimeout));
			}
			if (statementTimeout != null) {
				statement.execute("SET SESSION max_execution_time = " + Math.max(1, statementTimeout.toMillis()));
			}
		}
	}

	/**
	 * {@code max_execution_time} limits only {@code SELECT}; the DDL that creates
	 * partitions is limited by the JDBC query timeout, which Connector/J enforces
	 * with {@code KILL QUERY}. A killed DDL statement is rolled back as a whole
	 * (atomic DDL, MySQL 8.0 and later).
	 */
	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return statementTimeout == null ? 0 : (int) Math.min(Integer.MAX_VALUE, seconds(statementTimeout));
	}

	/**
	 * @return whole seconds, rounded up, at least 1: {@code lock_wait_timeout}
	 *         takes whole seconds only
	 */
	static long seconds(Duration duration) {
		long seconds = duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0);
		return Math.max(1, seconds);
	}

	@Override
	public void runEnded(Connection connection) throws SQLException {
		detachTimeouts.remove(connection);
		Map<String, String> saved = savedSettings.remove(connection);
		if (saved != null) {
			restoreSessionSettings(connection, saved);
		}
		release(connection, heldLocks);
		release(connection, sessionLocks);
	}

	@Override
	public void transactionEnded(Connection connection) throws SQLException {
		if (tableLocks.remove(connection)) {
			try (Statement statement = connection.createStatement()) {
				statement.execute("UNLOCK TABLES");
			}
		}
		release(connection, heldLocks);
	}

	private static void release(Connection connection, Map<Connection, Set<String>> locks) throws SQLException {
		Set<String> names = locks.remove(connection);
		if (names == null) {
			return;
		}
		for (String name : names) {
			try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
				statement.setString(1, name);
				statement.executeQuery().close();
			}
		}
	}

	@Override
	public boolean tryLock(Connection connection, ParentTableIdentity parent) throws SQLException {
		return getLock(connection, parent, 0, heldLocks);
	}

	@Override
	public boolean lock(Connection connection, ParentTableIdentity parent, Duration wait) throws SQLException {
		return getLock(connection, parent, wait == null ? 0 : seconds(wait), heldLocks);
	}

	/**
	 * The run lock for the steps of a detach outside a transaction: it is kept when
	 * a transaction ends, until {@link #unlockSession}.
	 */
	@Override
	public boolean tryLockSession(Connection connection, ParentTableIdentity parent) throws SQLException {
		return getLock(connection, parent, 0, sessionLocks);
	}

	@Override
	public boolean unlockSession(Connection connection, ParentTableIdentity parent) throws SQLException {
		String name = lockName(parent);
		Set<String> names = sessionLocks.get(connection);
		if (names == null || !names.remove(name)) {
			return false;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
			statement.setString(1, name);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getInt(1) == 1;
			}
		}
	}

	private boolean getLock(Connection connection, ParentTableIdentity parent, long seconds,
			Map<Connection, Set<String>> locks) throws SQLException {
		String name = lockName(parent);
		// GET_LOCK counts: a name that the session holds is not taken twice
		for (Map<Connection, Set<String>> held : List.of(heldLocks, sessionLocks)) {
			Set<String> names = held.get(connection);
			if (names != null && names.contains(name)) {
				return true;
			}
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(?, ?)")) {
			statement.setString(1, name);
			statement.setLong(2, seconds);
			try (ResultSet rs = statement.executeQuery()) {
				boolean locked = rs.next() && rs.getInt(1) == 1;
				if (locked) {
					locks.computeIfAbsent(connection, c -> new LinkedHashSet<>()).add(name);
				}
				return locked;
			}
		}
	}

	/**
	 * @return {@code sqlapp:partition:} and a hash of the database and table names,
	 *         within the 64 characters of a MySQL lock name
	 */
	static String lockName(ParentTableIdentity parent) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest
					.digest((parent.schemaName() + "\u0000" + parent.tableName()).getBytes(StandardCharsets.UTF_8));
			return LOCK_PREFIX + HexFormat.of().formatHex(hash).substring(0, 40);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		Map<String, String> saved = new LinkedHashMap<>();
		saved.put("lock_wait_timeout", queryString(connection, "SELECT @@SESSION.lock_wait_timeout"));
		saved.put("max_execution_time", queryString(connection, "SELECT @@SESSION.max_execution_time"));
		detachTimeouts.put(connection, queryTimeoutSeconds(statementTimeout));
		try (Statement statement = connection.createStatement()) {
			if (lockTimeout != null) {
				statement.execute("SET SESSION lock_wait_timeout = " + seconds(lockTimeout));
			}
			if (statementTimeout != null) {
				statement.execute("SET SESSION max_execution_time = " + Math.max(1, statementTimeout.toMillis()));
			}
		}
		return saved;
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			for (Map.Entry<String, String> entry : settings.entrySet()) {
				if (entry.getValue() != null && entry.getValue().matches("[0-9]+")) {
					statement.execute("SET SESSION " + entry.getKey() + " = " + entry.getValue());
				}
			}
		}
		for (Map.Entry<String, String> entry : settings.entrySet()) {
			if (entry.getValue() != null
					&& !entry.getValue().equals(queryString(connection, "SELECT @@SESSION." + entry.getKey()))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Checks the privileges for {@code ALTER TABLE ... ADD PARTITION} and
	 * {@code REORGANIZE PARTITION}: {@code ALTER} on the table, granted to the user
	 * directly on the table, its database or globally. Privileges given through
	 * roles are not seen and give {@code UNKNOWN}.
	 */
	@Override
	public PermissionCheck checkPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		if (partitionSchemaName != null && !partitionSchemaName.equals(parent.schemaName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"A MySQL partition is in the database of its table, not in " + partitionSchemaName);
		}
		return hasPrivilege(connection, parent.schemaName(), parent.tableName(), "ALTER") ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"The ALTER privilege on " + parent.schemaName() + "." + parent.tableName()
								+ " is not granted directly to the user (privileges through roles are not seen)");
	}

	/**
	 * Checks the privileges of a detach: {@code PROCESS}, to read the ids of the
	 * partitions in {@code INNODB_TABLES}; {@code ALTER}, {@code DROP},
	 * {@code INSERT} and {@code SELECT} on the table; {@code CREATE} and
	 * {@code LOCK TABLES} on its database. Privileges given through roles are not
	 * seen and give {@code UNKNOWN}.
	 */
	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		if (partitionSchemaName != null && !partitionSchemaName.equals(parent.schemaName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"A MySQL partition is in the database of its table, not in " + partitionSchemaName);
		}
		if (!isPlain(parent.schemaName()) || !isPlain(parent.tableName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED, PLAIN_NAMES);
		}
		List<String> missing = new ArrayList<>();
		if (!hasGlobalPrivilege(connection, "PROCESS")) {
			missing.add("PROCESS");
		}
		for (String privilege : List.of("ALTER", "DROP", "INSERT", "SELECT")) {
			if (!hasPrivilege(connection, parent.schemaName(), parent.tableName(), privilege)) {
				missing.add(privilege);
			}
		}
		for (String privilege : List.of("CREATE", "LOCK TABLES")) {
			if (!hasSchemaPrivilege(connection, parent.schemaName(), privilege)) {
				missing.add(privilege + " on the database");
			}
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"Detaching from " + parent.schemaName() + "." + parent.tableName()
								+ " needs privileges that are not granted directly to the user: " + missing
								+ " (privileges through roles are not seen)");
	}

	/** Why names that InnoDB encodes are refused. */
	static final String PLAIN_NAMES = "Expiry on MySQL needs database, table and partition names of letters, digits, _ and $";

	/**
	 * @return {@code true} for a name whose {@code INNODB_TABLES} form
	 *         {@link #innodbName} gives with certainty
	 */
	static boolean isPlain(String name) {
		return name != null && name.matches("[A-Za-z0-9_$]+");
	}

	private static void requirePlain(String... names) throws SQLException {
		for (String name : names) {
			if (!isPlain(name)) {
				throw new SQLException(PLAIN_NAMES + ": " + name, "HY000");
			}
		}
	}

	/**
	 * The state of a partition and of the table with its name in the same database,
	 * which a detach creates:
	 * <ul>
	 * <li>partition, no table: {@code ATTACHED}, with the id of the partition</li>
	 * <li>partition and table: {@code DETACH_PENDING}, with the smaller of the two
	 * ids. The table was created after the partition, so the smaller id is that of
	 * the partition before the exchange and of the table after it.</li>
	 * <li>table only: {@code DETACHED}, with the id of the table, or
	 * {@code NOT_ORDINARY} when it is partitioned</li>
	 * </ul>
	 */
	/**
	 * The state of a partition and of the table with its name in the same database,
	 * which a detach creates:
	 * <ul>
	 * <li>partition, no table: {@code ATTACHED}, with the id of the partition</li>
	 * <li>partition and table: {@code DETACH_PENDING}, with the smaller of the two
	 * ids. The table was created after the partition, so the smaller id is that of
	 * the partition before the exchange and of the table after it.</li>
	 * <li>table only: {@code DETACHED}, with the id of the table, or
	 * {@code NOT_ORDINARY} when it is partitioned</li>
	 * </ul>
	 */
	@Override
	public PartitionState partitionState(Connection connection, ParentTableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		if (schemaName == null || !schemaName.equals(parent.schemaName())) {
			return PartitionState.missing();
		}
		requirePlain(parent.schemaName(), parent.tableName(), tableName);
		boolean partition = partitionExists(connection, parent, tableName);
		Boolean partitioned = tablePartitioned(connection, schemaName, tableName);
		Long partitionId = partition ? innodbId(connection, partitionKey(parent, tableName), false) : null;
		Long tableId = partitioned != null
				? innodbId(connection, innodbName(schemaName) + "/" + innodbName(tableName), partitioned)
				: null;
		if (partition && partitioned == null) {
			return new PartitionState(partitionId, PartitionState.Kind.ATTACHED);
		}
		if (partition) {
			Long id = partitionId == null || tableId == null ? null : Math.min(partitionId, tableId);
			return new PartitionState(id, PartitionState.Kind.DETACH_PENDING);
		}
		if (partitioned != null) {
			return new PartitionState(tableId,
					partitioned ? PartitionState.Kind.NOT_ORDINARY : PartitionState.Kind.DETACHED);
		}
		return PartitionState.missing();
	}

	/**
	 * @return the partitions of the table that have a table with their name in the
	 *         same database: a detach that started and did not finish
	 */
	@Override
	public List<String> pendingDetaches(Connection connection, ParentTableIdentity parent) throws SQLException {
		Set<String> tables = new java.util.HashSet<>();
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = ?")) {
			statement.setString(1, parent.schemaName());
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					tables.add(rs.getString(1));
				}
			}
		}
		List<String> result = new ArrayList<>();
		for (String partition : partitionNames(connection, parent.schemaName(), parent.tableName())) {
			if (tables.contains(partition)) {
				result.add(parent.schemaName() + "." + partition);
			}
		}
		return result;
	}

	/**
	 * Runs the steps of a detach that are not done yet, checking the tables between
	 * them, so that an interrupted detach is finished by the next run:
	 * <ol>
	 * <li>the table with the name of the partition is created when it is missing,
	 * and its partitioning removed while it is partitioned and empty;</li>
	 * <li>under {@code LOCK TABLES} of both tables, the partition is exchanged when
	 * the table is empty (an interrupted run may have exchanged it already: then
	 * the table holds the rows and the partition is empty; both with rows stops the
	 * detach);</li>
	 * <li>the partition, now empty, is dropped, still under the lock, so no row
	 * written in the meantime is dropped with it.</li>
	 * </ol>
	 */
	@Override
	public void executeDetach(Connection connection, ParentTableIdentity parent,
			com.sqlapp.data.db.partition.PlannedPartition detach, List<String> executed) throws SQLException {
		List<com.sqlapp.data.db.sql.SqlOperation> sql = detach.sql();
		if (sql.size() != 6) {
			throw new SQLException("A MySQL detach has 6 statements, not " + sql.size(), "HY000");
		}
		String schema = parent.schemaName();
		String name = detach.name();
		requirePlain(schema, parent.tableName(), name);
		String table = MySqlPartitionDdlFactory.quote(schema) + "." + MySqlPartitionDdlFactory.quote(name);
		String partitionRows = "SELECT COUNT(*) FROM " + MySqlPartitionDdlFactory.quote(schema) + "."
				+ MySqlPartitionDdlFactory.quote(parent.tableName()) + " PARTITION ("
				+ MySqlPartitionDdlFactory.quote(name) + ")";
		int timeout = detachTimeouts.getOrDefault(connection, 0);
		boolean partition = partitionExists(connection, parent, name);
		Boolean partitioned = tablePartitioned(connection, schema, name);
		if (!partition) {
			if (Boolean.FALSE.equals(partitioned)) {
				// detached by an earlier run
				return;
			}
			throw new SQLException("The partition " + name + " is not found", "HY000");
		}
		if (partitioned == null) {
			run(connection, sql.get(0), timeout, executed);
			partitioned = Boolean.TRUE;
		}
		if (partitioned) {
			if (count(connection, "SELECT COUNT(*) FROM " + table) != 0) {
				throw new SQLException("The table " + table + " is partitioned and has rows; it is not the empty table"
						+ " that the detach creates", "HY000");
			}
			run(connection, sql.get(1), timeout, executed);
		}
		run(connection, sql.get(2), timeout, executed);
		try {
			long inTable = count(connection, "SELECT COUNT(*) FROM " + table);
			if (inTable == 0) {
				run(connection, sql.get(3), timeout, executed);
			} else if (count(connection, partitionRows) != 0) {
				throw new SQLException("Both the partition " + name + " and the table " + table
						+ " have rows; the detach is not finished automatically", "HY000");
			}
			// no other session writes while the tables are locked
			if (count(connection, partitionRows) != 0) {
				throw new SQLException("The partition " + name + " still has rows after the exchange", "HY000");
			}
			run(connection, sql.get(4), timeout, executed);
		} finally {
			run(connection, sql.get(5), 0, executed);
		}
	}

	private static void run(Connection connection, com.sqlapp.data.db.sql.SqlOperation operation, int timeout,
			List<String> executed) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			if (timeout > 0) {
				statement.setQueryTimeout(timeout);
			}
			statement.execute(operation.getSqlText());
		}
		executed.add(operation.getSqlText());
	}

	private static long count(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private static boolean partitionExists(Connection connection, ParentTableIdentity parent, String name)
			throws SQLException {
		return partitionNames(connection, parent.schemaName(), parent.tableName()).stream()
				.anyMatch(n -> n.equalsIgnoreCase(name));
	}

	private static List<String> partitionNames(Connection connection, String schemaName, String tableName)
			throws SQLException {
		List<String> names = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT PARTITION_NAME FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?"
						+ " AND PARTITION_NAME IS NOT NULL ORDER BY PARTITION_ORDINAL_POSITION")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
		}
		return names;
	}

	/**
	 * @return {@code null} when there is no base table of the name, otherwise
	 *         whether it is partitioned
	 */
	private static Boolean tablePartitioned(Connection connection, String schemaName, String tableName)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT CREATE_OPTIONS FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?"
						+ " AND TABLE_TYPE = 'BASE TABLE'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				String options = rs.getString(1);
				return options != null && options.toLowerCase(java.util.Locale.ROOT).contains("partitioned");
			}
		}
	}

	private static String partitionKey(ParentTableIdentity parent, String partition) {
		return innodbName(parent.schemaName()) + "/" + innodbName(parent.tableName()) + "#p#"
				+ innodbName(partition).toLowerCase(java.util.Locale.ROOT);
	}

	/**
	 * @param partitioned {@code true} for a partitioned table: the smallest id of
	 *                    its partitions
	 * @return the {@code TABLE_ID}, or {@code null}
	 */
	private static Long innodbId(Connection connection, String name, boolean partitioned) throws SQLException {
		String sql = partitioned
				? "SELECT MIN(TABLE_ID) FROM information_schema.INNODB_TABLES WHERE NAME LIKE ? ESCAPE '!'"
				: "SELECT TABLE_ID FROM information_schema.INNODB_TABLES WHERE NAME = ?";
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, partitioned ? like(name) + "#p#%" : name);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				long id = rs.getLong(1);
				return rs.wasNull() ? null : id;
			}
		}
	}

	/**
	 * Reads tables by their InnoDB {@code TABLE_ID}; a partition is marked as one.
	 */
	@Override
	public Map<Long, TableState> tablesById(Connection connection, java.util.Collection<Long> ids) throws SQLException {
		Map<Long, TableState> result = new LinkedHashMap<>();
		if (ids.isEmpty()) {
			return result;
		}
		String marks = String.join(", ", java.util.Collections.nCopies(ids.size(), "?"));
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT TABLE_ID, NAME FROM information_schema.INNODB_TABLES WHERE TABLE_ID IN (" + marks + ")")) {
			int i = 1;
			for (Long id : ids) {
				statement.setLong(i++, id);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String name = rs.getString(2);
					int slash = name.indexOf('/');
					String schema = fromInnodbName(name.substring(0, slash));
					String table = name.substring(slash + 1);
					boolean partition = table.contains("#p#") || table.contains("#P#");
					result.put(rs.getLong(1),
							new TableState(rs.getLong(1), schema, fromInnodbName(table), true, partition, false));
				}
			}
		}
		return result;
	}

	/** The reverse of {@link #innodbName}. */
	static String fromInnodbName(String name) {
		StringBuilder builder = new StringBuilder();
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (c == '@' && i + 4 < name.length() && name.substring(i + 1, i + 5).matches("[0-9a-f]{4}")) {
				builder.appendCodePoint(Integer.parseInt(name.substring(i + 1, i + 5), 16));
				i += 4;
			} else {
				builder.append(c);
			}
		}
		return builder.toString();
	}

	/**
	 * A table moves to another database with {@code RENAME TABLE} when the database
	 * exists, no table there has its name, and it has no triggers, which MySQL does
	 * not move to another database.
	 */
	@Override
	public ArchiveCheck checkArchive(Connection connection, long tableId, String schemaName) throws SQLException {
		TableState state = tablesById(connection, List.of(tableId)).get(tableId);
		boolean exists;
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = ?")) {
			statement.setString(1, schemaName);
			try (ResultSet rs = statement.executeQuery()) {
				exists = rs.next() && rs.getLong(1) > 0;
			}
		}
		List<String> conflicts = new ArrayList<>();
		if (state != null) {
			if (tablePartitioned(connection, schemaName, state.name()) != null) {
				conflicts.add("table " + state.name());
			}
			try (PreparedStatement statement = connection.prepareStatement(
					"SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE EVENT_OBJECT_SCHEMA = ?"
							+ " AND EVENT_OBJECT_TABLE = ?")) {
				statement.setString(1, state.schemaName());
				statement.setString(2, state.name());
				try (ResultSet rs = statement.executeQuery()) {
					while (rs.next()) {
						conflicts.add(
								"trigger " + rs.getString(1) + " (MySQL does not move triggers to another database)");
					}
				}
			}
		}
		return new ArchiveCheck(exists, conflicts);
	}

	/** {@code LOCK TABLES ... WRITE}, released when the transaction ends. */
	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("LOCK TABLES " + MySqlPartitionDdlFactory.quote(schemaName) + "."
					+ MySqlPartitionDdlFactory.quote(tableName) + " WRITE");
		}
		tableLocks.add(connection);
	}

	/**
	 * Checks a move or a drop: no view uses the table (MySQL keeps such a view and
	 * it fails afterwards), and the privileges, granted directly: {@code DROP},
	 * {@code SELECT} and {@code LOCK TABLES} on the table, and for a move
	 * {@code ALTER} on it and {@code CREATE} and {@code INSERT} on the archive
	 * database.
	 */
	@Override
	public PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		TableState state = tablesById(connection, List.of(tableId)).get(tableId);
		if (state == null) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "The table " + tableId + " is not found");
		}
		List<String> views = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT VIEW_SCHEMA, VIEW_NAME FROM information_schema.VIEW_TABLE_USAGE WHERE TABLE_SCHEMA = ?"
						+ " AND TABLE_NAME = ?")) {
			statement.setString(1, state.schemaName());
			statement.setString(2, state.name());
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					views.add(rs.getString(1) + "." + rs.getString(2));
				}
			}
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "The views that use " + state.schemaName() + "."
					+ state.name() + " cannot be read: " + e.getMessage());
		}
		if (!views.isEmpty()) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"Views use " + state.schemaName() + "." + state.name() + ": " + views);
		}
		List<String> missing = new ArrayList<>();
		List<String> onTable = archiveSchemaName == null ? List.of("DROP", "SELECT")
				: List.of("ALTER", "DROP", "SELECT");
		for (String privilege : onTable) {
			if (!hasPrivilege(connection, state.schemaName(), state.name(), privilege)) {
				missing.add(privilege);
			}
		}
		if (!hasSchemaPrivilege(connection, state.schemaName(), "LOCK TABLES")) {
			missing.add("LOCK TABLES on " + state.schemaName());
		}
		if (archiveSchemaName != null) {
			for (String privilege : List.of("CREATE", "INSERT")) {
				if (!hasSchemaPrivilege(connection, archiveSchemaName, privilege)) {
					missing.add(privilege + " on " + archiveSchemaName);
				}
			}
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"Privileges that are not granted directly to the user: " + missing
								+ " (privileges through roles are not seen)");
	}

	static boolean hasGlobalPrivilege(Connection connection, String privilege) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?")) {
			statement.setString(1, grantee(connection));
			statement.setString(2, privilege);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getLong(1) > 0;
			}
		}
	}

	static boolean hasSchemaPrivilege(Connection connection, String schemaName, String privilege) throws SQLException {
		if (hasGlobalPrivilege(connection, privilege)) {
			return true;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COUNT(*) FROM information_schema.SCHEMA_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?"
						+ " AND TABLE_SCHEMA = ?")) {
			statement.setString(1, grantee(connection));
			statement.setString(2, privilege);
			statement.setString(3, schemaName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getLong(1) > 0;
			}
		}
	}

	static boolean hasPrivilege(Connection connection, String schemaName, String tableName, String privilege)
			throws SQLException {
		String sql = "SELECT (SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?)"
				+ " + (SELECT COUNT(*) FROM information_schema.SCHEMA_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?"
				+ " AND TABLE_SCHEMA = ?)"
				+ " + (SELECT COUNT(*) FROM information_schema.TABLE_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?"
				+ " AND TABLE_SCHEMA = ? AND TABLE_NAME = ?)";
		String grantee = grantee(connection);
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, grantee);
			statement.setString(2, privilege);
			statement.setString(3, grantee);
			statement.setString(4, privilege);
			statement.setString(5, schemaName);
			statement.setString(6, grantee);
			statement.setString(7, privilege);
			statement.setString(8, schemaName);
			statement.setString(9, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getLong(1) > 0;
			}
		}
	}

	/**
	 * @return {@code 'user'@'host'} of {@code CURRENT_USER()}, as the privilege
	 *         tables of {@code information_schema} name the grantee
	 */
	private static String grantee(Connection connection) throws SQLException {
		String user = queryString(connection, "SELECT CURRENT_USER()");
		int at = user == null ? -1 : user.lastIndexOf('@');
		if (at < 0) {
			return "''";
		}
		return "'" + user.substring(0, at) + "'@'" + user.substring(at + 1) + "'";
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT UTC_TIMESTAMP(6)");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, LocalDateTime.class).toInstant(ZoneOffset.UTC);
		}
	}

	/**
	 * Resolves an expression key from {@code information_schema}: the method and
	 * expression of the partitioning and the type of the column.
	 */
	@Override
	public PartitionKey resolveKey(Connection connection, String schemaName, String tableName) throws SQLException {
		Table table = new Table(tableName);
		table.setSchemaName(schemaName);
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT PARTITION_METHOD, PARTITION_EXPRESSION, SUBPARTITION_METHOD FROM information_schema.PARTITIONS"
						+ " WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND PARTITION_NAME IS NOT NULL"
						+ " ORDER BY PARTITION_ORDINAL_POSITION LIMIT 1")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					throw new PartitionKey.UnsupportedKeyException("the table is not partitioned");
				}
				table.toPartitioning();
				table.getPartitioning().setPartitioningType(PartitioningType.parse(rs.getString(1)));
				table.getPartitioning().setSubPartitioningType(PartitioningType.parse(rs.getString(3)));
				table.getPartitioning().getPartitioningColumns().addExpression(rs.getString(2));
			}
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COLUMN_NAME, DATA_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					Column column = new Column(rs.getString(1));
					column.setDataTypeName(rs.getString(2));
					table.getColumns().add(column);
				}
			}
		}
		return MySqlPartitionKeys.recognize(table).toPartitionKey();
	}

	@Override
	public FailureKind classify(SQLException e) {
		int code = e.getErrorCode();
		if (code == 1205) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (code == 3024 || code == 1317 || code == 1028) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (e instanceof java.sql.SQLTimeoutException) {
			// the JDBC query timeout of the driver
			return FailureKind.STATEMENT_TIMEOUT;
		}
		String state = e.getSQLState();
		if (state != null && state.startsWith("08")) {
			return FailureKind.CONNECTION;
		}
		if (state == null && code == 0) {
			return FailureKind.OTHER;
		}
		return FailureKind.DDL_ERROR;
	}

	private static String queryString(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static Integer queryInt(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getInt(1) : null;
		}
	}
}
