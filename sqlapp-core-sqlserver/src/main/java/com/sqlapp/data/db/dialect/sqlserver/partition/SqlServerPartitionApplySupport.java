/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.partition;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.DefaultPartitionRows;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.util.CommonUtils;

/**
 * Database operations of partition maintenance on SQL Server 2016 SP1 and
 * later. See {@code docs/development/partition-sqlserver.md}.
 */
public class SqlServerPartitionApplySupport implements PartitionApplySupport {

	/** SQL Server lock timeout error number. */
	static final int ERROR_LOCK_TIMEOUT = 1222;

	private final Map<Connection, Integer> savedLockTimeouts = Collections.synchronizedMap(new IdentityHashMap<>());

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT CAST(r.database_guid AS nvarchar(64)), DB_NAME(), CAST(SERVERPROPERTY('ServerName') AS nvarchar(256))"
								+ " FROM sys.database_recovery_status r WHERE r.database_id = DB_ID()")) {
			if (rs.next()) {
				String guid = rs.getString(1);
				String dbName = rs.getString(2);
				String serverName = rs.getString(3);
				if (!CommonUtils.isEmpty(guid)) {
					// database_guid is identical across Always On Availability Group replicas
					return new DatabaseIdentity("sqlserver-db:" + guid + ":" + dbName,
							serverName == null ? guid : serverName, "sqlserver");
				}
				if (!CommonUtils.isEmpty(serverName)) {
					return new DatabaseIdentity("sqlserver:" + serverName + ":" + dbName, serverName, "sqlserver");
				}
			}
		} catch (SQLException ignored) {
		}
		return DatabaseIdentity.UNKNOWN;
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT CAST(SERVERPROPERTY('EngineEdition') AS int), CAST(SERVERPROPERTY('ProductVersion') AS nvarchar(64))")) {
			if (rs.next()) {
				int edition = rs.getInt(1);
				String version = rs.getString(2);
				// Azure SQL Database (5) and Azure SQL Managed Instance (8) stay disabled until
				// verified
				if (edition == 5 || edition == 8) {
					return "SQL Server partition maintenance is not enabled for Azure SQL (EngineEdition=" + edition
							+ ")";
				}
				if (!isAtLeast2016Sp1(version)) {
					return "SQL Server partition maintenance requires SQL Server 2016 SP1 (13.0.4001) or later: "
							+ version;
				}
			}
		}
		return null;
	}

	static boolean isAtLeast2016Sp1(String productVersion) {
		if (CommonUtils.isEmpty(productVersion)) {
			return false;
		}
		String[] parts = productVersion.split("\\.");
		try {
			int major = Integer.parseInt(parts[0]);
			if (major > 13) {
				return true;
			}
			if (major < 13) {
				return false;
			}
			int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
			int build = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
			return minor > 0 || build >= 4001;
		} catch (NumberFormatException e) {
			return false;
		}
	}

	@Override
	public ParentTableIdentity resolveParent(Connection connection, String schemaName, String tableName)
			throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement ps = connection.prepareStatement("SELECT t.object_id, s.name, t.name FROM sys.tables t"
				+ " JOIN sys.schemas s ON s.schema_id = t.schema_id"
				+ " JOIN sys.indexes i ON i.object_id = t.object_id AND i.index_id IN (0, 1)"
				+ " JOIN sys.partition_schemes ps ON ps.data_space_id = i.data_space_id"
				+ " WHERE s.name = ? AND t.name = ?")) {
			ps.setString(1, schemaName);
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
		if (!savedLockTimeouts.containsKey(connection)) {
			try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT @@LOCK_TIMEOUT")) {
				if (rs.next()) {
					savedLockTimeouts.put(connection, rs.getInt(1));
				}
			}
		}
		if (lockTimeout != null) {
			long ms = Math.max(1, lockTimeout.toMillis());
			try (Statement st = connection.createStatement()) {
				st.execute("SET LOCK_TIMEOUT " + ms);
			}
		}
	}

	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		if (statementTimeout == null) {
			return 0;
		}
		long seconds = statementTimeout.getSeconds() + (statementTimeout.getNano() > 0 ? 1 : 0);
		return (int) Math.min(Integer.MAX_VALUE, Math.max(1, seconds));
	}

	@Override
	public void runEnded(Connection connection) throws SQLException {
		Integer saved = savedLockTimeouts.remove(connection);
		if (saved != null) {
			try (Statement st = connection.createStatement()) {
				st.execute("SET LOCK_TIMEOUT " + saved);
			}
		}
	}

	@Override
	public boolean tryLock(Connection connection, ParentTableIdentity parent) throws SQLException {
		return appLock(connection, parent, 0);
	}

	@Override
	public boolean lock(Connection connection, ParentTableIdentity parent, Duration wait) throws SQLException {
		int ms = wait == null ? 0 : (int) Math.min(Integer.MAX_VALUE, Math.max(0, wait.toMillis()));
		return appLock(connection, parent, ms);
	}

	private static boolean appLock(Connection connection, ParentTableIdentity parent, int timeoutMs)
			throws SQLException {
		String resource = "sqlapp:partition:" + parent.id();
		try (CallableStatement cs = connection.prepareCall(
				"{? = call sp_getapplock(@Resource = ?, @LockMode = 'Exclusive', @LockOwner = 'Transaction', @LockTimeout = ?)}")) {
			cs.registerOutParameter(1, Types.INTEGER);
			cs.setString(2, resource);
			cs.setInt(3, timeoutMs);
			cs.execute();
			return cs.getInt(1) >= 0;
		}
	}

	@Override
	public PermissionCheck checkPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		List<String> missing = new ArrayList<>();
		String qualified = SqlServerPartitionDdlFactory.quote(parent.schemaName()) + "."
				+ SqlServerPartitionDdlFactory.quote(parent.tableName());
		if (!hasPerm(connection, qualified, "OBJECT", "ALTER")) {
			missing.add("ALTER on " + parent.schemaName() + "." + parent.tableName());
		}
		if (!hasPerm(connection, null, "DATABASE", "ALTER ANY DATASPACE")) {
			missing.add("ALTER ANY DATASPACE on database");
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.DENIED,
						"Missing permissions: " + String.join(", ", missing));
	}

	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		PermissionCheck base = checkPermissions(connection, parent, partitionSchemaName);
		List<String> missing = new ArrayList<>();
		if (base.result() == PermissionCheck.Result.DENIED) {
			missing.add(base.message());
		}
		String schema = partitionSchemaName != null ? partitionSchemaName : parent.schemaName();
		if (!hasPerm(connection, null, "DATABASE", "CREATE TABLE")) {
			missing.add("CREATE TABLE on database");
		}
		if (!hasPerm(connection, SqlServerPartitionDdlFactory.quote(schema), "SCHEMA", "ALTER")) {
			missing.add("ALTER on schema " + schema);
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.DENIED, String.join("; ", missing));
	}

	@Override
	public PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		Map<Long, TableState> states = tablesById(connection, List.of(tableId));
		TableState state = states.get(tableId);
		if (state == null) {
			return PermissionCheck.granted();
		}
		List<String> missing = new ArrayList<>();
		String qualified = SqlServerPartitionDdlFactory.quote(state.schemaName()) + "."
				+ SqlServerPartitionDdlFactory.quote(state.name());
		if (!hasPerm(connection, qualified, "OBJECT", "CONTROL")) {
			missing.add("CONTROL on " + state.schemaName() + "." + state.name());
		}
		if (archiveSchemaName != null
				&& !hasPerm(connection, SqlServerPartitionDdlFactory.quote(archiveSchemaName), "SCHEMA", "ALTER")) {
			missing.add("ALTER on schema " + archiveSchemaName);
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.DENIED,
						"Missing permissions: " + String.join(", ", missing));
	}

	private static boolean hasPerm(Connection connection, String securable, String securableClass, String permission)
			throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement("SELECT HAS_PERMS_BY_NAME(?, ?, ?)")) {
			if (securable == null) {
				ps.setNull(1, Types.NVARCHAR);
			} else {
				ps.setString(1, securable);
			}
			ps.setString(2, securableClass);
			ps.setString(3, permission);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() && rs.getInt(1) == 1;
			}
		}
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT SYSDATETIMEOFFSET()")) {
			if (rs.next()) {
				OffsetDateTime odt = rs.getObject(1, OffsetDateTime.class);
				if (odt != null) {
					return odt.toInstant();
				}
			}
		}
		throw new SQLException("SYSDATETIMEOFFSET() returned no value");
	}

	@Override
	public PartitionState partitionState(Connection connection, ParentTableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		String schema = schemaName != null ? schemaName : parent.schemaName();
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT t.object_id FROM sys.tables t JOIN sys.schemas s ON s.schema_id = t.schema_id"
						+ " WHERE s.name = ? AND t.name = ?")) {
			ps.setString(1, schema);
			ps.setString(2, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return new PartitionState(rs.getLong(1), PartitionState.Kind.DETACHED);
				}
			}
		}
		// Check whether parent currently has a detachable RANGE RIGHT partition
		// matching tableName
		String query = "SELECT CONVERT(nvarchar(128), prv.value, 126) FROM sys.indexes i"
				+ " JOIN sys.partition_schemes ps ON ps.data_space_id = i.data_space_id"
				+ " JOIN sys.partition_functions pf ON pf.function_id = ps.function_id"
				+ " JOIN sys.partition_range_values prv ON prv.function_id = pf.function_id"
				+ " WHERE i.object_id = ? AND i.index_id IN (0, 1) AND pf.boundary_value_on_right = 1"
				+ " ORDER BY prv.boundary_id";
		List<String> values = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(query)) {
			ps.setLong(1, parent.id());
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					values.add(rs.getString(1));
				}
			}
		}
		for (int i = 1; i < values.size(); i++) {
			String expected = SqlServerPartitionInspector.stagingName(parent.tableName(), values.get(i - 1));
			if (expected.equalsIgnoreCase(tableName)) {
				return new PartitionState(0L, PartitionState.Kind.ATTACHED);
			}
		}
		return PartitionState.missing();
	}

	@Override
	public Map<Long, TableState> tablesById(Connection connection, Collection<Long> ids) throws SQLException {
		Map<Long, TableState> result = new LinkedHashMap<>();
		if (ids == null || ids.isEmpty()) {
			return result;
		}
		String placeholders = String.join(", ", ids.stream().map(id -> "?").toList());
		String sql = "SELECT t.object_id, s.name, t.name,"
				+ " CASE WHEN EXISTS (SELECT 1 FROM sys.indexes i JOIN sys.partition_schemes ps ON ps.data_space_id = i.data_space_id"
				+ " WHERE i.object_id = t.object_id AND i.index_id IN (0, 1)) THEN 1 ELSE 0 END AS is_partitioned"
				+ " FROM sys.tables t JOIN sys.schemas s ON s.schema_id = t.schema_id" + " WHERE t.object_id IN ("
				+ placeholders + ")";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			int i = 1;
			for (Long id : ids) {
				ps.setLong(i++, id);
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					long id = rs.getLong(1);
					boolean partitioned = rs.getInt(4) == 1;
					result.put(id, new TableState(id, rs.getString(2), rs.getString(3), !partitioned, false, false));
				}
			}
		}
		return result;
	}

	@Override
	public ArchiveCheck checkArchive(Connection connection, long tableId, String schemaName) throws SQLException {
		boolean schemaExists = false;
		try (PreparedStatement ps = connection.prepareStatement("SELECT 1 FROM sys.schemas WHERE name = ?")) {
			ps.setString(1, schemaName);
			try (ResultSet rs = ps.executeQuery()) {
				schemaExists = rs.next();
			}
		}
		if (!schemaExists) {
			return new ArchiveCheck(false, List.of());
		}
		Map<Long, TableState> states = tablesById(connection, List.of(tableId));
		TableState table = states.get(tableId);
		if (table == null) {
			return new ArchiveCheck(true, List.of());
		}
		List<String> conflicts = new ArrayList<>();
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT o.name FROM sys.objects o JOIN sys.schemas s ON s.schema_id = o.schema_id"
						+ " WHERE s.name = ? AND o.name = ?")) {
			ps.setString(1, schemaName);
			ps.setString(2, table.name());
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					conflicts.add("object " + rs.getString(1));
				}
			}
		}
		return new ArchiveCheck(true, conflicts);
	}

	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		String qualified = CommonUtils.isEmpty(schemaName) ? SqlServerPartitionDdlFactory.quote(tableName)
				: SqlServerPartitionDdlFactory.quote(schemaName) + "." + SqlServerPartitionDdlFactory.quote(tableName);
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT TOP (0) 1 FROM " + qualified + " WITH (TABLOCKX, HOLDLOCK)")) {
			rs.next();
		}
	}

	@Override
	public DefaultPartitionRows.Facts readDefaultPartition(Connection connection, String parentSchemaName,
			String parentName, String schemaName, String name) throws SQLException {
		return new DefaultPartitionRows.Facts(0, true, List.of(), List.of(), List.of(), List.of(), List.of(), false);
	}

	@Override
	public FailureKind classify(SQLException e) {
		for (Throwable current = e; current != null; current = current.getCause()) {
			if (current instanceof SQLException sql) {
				if (sql.getErrorCode() == ERROR_LOCK_TIMEOUT) {
					return FailureKind.LOCK_TIMEOUT;
				}
				String state = sql.getSQLState();
				if ("HYT00".equals(state)) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (state != null && state.startsWith("08")) {
					return FailureKind.CONNECTION;
				}
			}
		}
		return FailureKind.DDL_ERROR;
	}
}
