package com.sqlapp.data.db.dialect.postgres.partition;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.DefaultPartitionRows;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.data.db.partition.PartitionKey;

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
 * <li>Expression keys: {@code partexprs}, read and recognized by
 * {@link PostgresPartitionKeyRecognizer}; the 3-argument {@code date_trunc}
 * computed by the server.</li>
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

	/** The catalog query of {@link #resolveKey}. */
	static final String KEY_QUERY = "SELECT p.partstrat::text, p.partattrs::text, p.partexprs::text, "
			+ "oc.opcname, oc.opcdefault, oc.opcintype::bigint, "
			+ "'pg_catalog.date_trunc(text,timestamp without time zone)'::pg_catalog.regprocedure::oid::bigint, "
			+ "'pg_catalog.timezone(text,timestamp with time zone)'::pg_catalog.regprocedure::oid::bigint, "
			+ "pg_catalog.to_regprocedure('pg_catalog.date_trunc(text,timestamp with time zone,text)')::oid::bigint, "
			+ "(SELECT pr.provolatile::text FROM pg_catalog.pg_proc pr WHERE pr.oid = "
			+ "pg_catalog.to_regprocedure('pg_catalog.date_trunc(text,timestamp with time zone,text)')), "
			+ "'pg_catalog.text'::pg_catalog.regtype::oid::bigint, "
			+ "'pg_catalog.timestamp'::pg_catalog.regtype::oid::bigint, "
			+ "'pg_catalog.timestamptz'::pg_catalog.regtype::oid::bigint, "
			+ "pg_catalog.current_setting('server_version_num')::int, "
			+ "(SELECT pg_catalog.array_agg(a.attnum::int ORDER BY a.attnum) FROM pg_catalog.pg_attribute a "
			+ "WHERE a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped), "
			+ "(SELECT pg_catalog.array_agg(a.attname::text ORDER BY a.attnum) FROM pg_catalog.pg_attribute a "
			+ "WHERE a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped), "
			+ "(SELECT pg_catalog.array_agg(a.atttypid::bigint ORDER BY a.attnum) FROM pg_catalog.pg_attribute a "
			+ "WHERE a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped), "
			+ "(SELECT pg_catalog.array_agg(pg_catalog.format_type(a.atttypid, a.atttypmod) ORDER BY a.attnum) "
			+ "FROM pg_catalog.pg_attribute a WHERE a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped) "
			+ "FROM pg_catalog.pg_partitioned_table p JOIN pg_catalog.pg_class c ON c.oid = p.partrelid "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
			+ "LEFT JOIN pg_catalog.pg_opclass oc ON oc.oid = p.partclass[0] WHERE n.nspname = ? AND c.relname = ?";

	/**
	 * Reads the key of the table with one catalog query and recognizes it with
	 * {@link PostgresPartitionKeyRecognizer}.
	 */
	@Override
	public PartitionKey resolveKey(Connection connection, String schemaName, String tableName) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(KEY_QUERY)) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					throw new PartitionKey.UnsupportedKeyException(
							"the partitioned table is not found: " + schemaName + "." + tableName);
				}
				return PostgresPartitionKeyRecognizer.recognize(catalog(rs));
			}
		}
	}

	private static PostgresPartitionKeyRecognizer.Catalog catalog(ResultSet rs) throws SQLException {
		Long truncZone = rs.getObject(9) == null ? null : rs.getLong(9);
		Object[] numbers = array(rs, 15);
		Object[] names = array(rs, 16);
		Object[] types = array(rs, 17);
		Object[] typeNames = array(rs, 18);
		Map<Integer, PostgresPartitionKeyRecognizer.Attribute> attributes = new HashMap<>();
		for (int i = 0; i < numbers.length; i++) {
			attributes.put(((Number) numbers[i]).intValue(), new PostgresPartitionKeyRecognizer.Attribute(
					(String) names[i], ((Number) types[i]).longValue(), (String) typeNames[i]));
		}
		return new PostgresPartitionKeyRecognizer.Catalog(rs.getString(1), rs.getString(2), rs.getString(3),
				rs.getString(4), rs.getBoolean(5), rs.getLong(6), rs.getLong(7), rs.getLong(8), truncZone,
				rs.getString(10), rs.getLong(11), rs.getLong(12), rs.getLong(13), rs.getInt(14), attributes);
	}

	private static Object[] array(ResultSet rs, int column) throws SQLException {
		java.sql.Array array = rs.getArray(column);
		return array == null ? new Object[0] : (Object[]) array.getArray();
	}

	/**
	 * Computes {@code pg_catalog.date_trunc(unit, value, zone)} on the server for
	 * the 3-argument form, so that the time zone data of the server decides the
	 * bounds.
	 */
	@Override
	public List<Instant> truncate(Connection connection, PartitionKey key, List<Instant> values)
			throws SQLException {
		if (!key.databaseBounds() || key.timeZone() == null) {
			throw new IllegalArgumentException("The key is not computed by the database: " + key.describe());
		}
		List<Instant> result = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT pg_catalog.date_trunc(?::pg_catalog.text, t.v::pg_catalog.timestamptz, ?::pg_catalog.text) "
						+ "FROM pg_catalog.unnest(?::pg_catalog.text[]) WITH ORDINALITY t(v, i) ORDER BY t.i")) {
			statement.setString(1, key.unit().unit().name().toLowerCase(java.util.Locale.ROOT));
			statement.setString(2, key.timeZone().getId());
			statement.setArray(3, connection.createArrayOf("text",
					values.stream().map(Instant::toString).toArray(String[]::new)));
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					result.add(rs.getObject(1, OffsetDateTime.class).toInstant());
				}
			}
		}
		if (result.size() != values.size()) {
			throw new SQLException("date_trunc returned " + result.size() + " values for " + values.size());
		}
		return result;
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
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog." + function + "(?, ?)")) {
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

	private static void setConfig(Connection connection, String name, String value, boolean local) throws SQLException {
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
	public Map<Long, TableState> tablesById(Connection connection, java.util.Collection<Long> ids)
			throws SQLException {
		Map<Long, TableState> result = new LinkedHashMap<>();
		if (ids.isEmpty()) {
			return result;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT c.oid, n.nspname, c.relname, "
				+ "c.relkind = 'r', c.relispartition, "
				+ "EXISTS (SELECT 1 FROM pg_catalog.pg_inherits i WHERE i.inhrelid = c.oid OR i.inhparent = c.oid) "
				+ "FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "WHERE c.oid::bigint = ANY (?) ORDER BY c.oid")) {
			statement.setArray(1, connection.createArrayOf("int8", ids.toArray(new Long[0])));
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					long oid = rs.getLong(1);
					result.put(oid, new TableState(oid, rs.getString(2), rs.getString(3), rs.getBoolean(4),
							rs.getBoolean(5), rs.getBoolean(6)));
				}
			}
		}
		return result;
	}

	/**
	 * {@code SET SCHEMA} moves the table, its indexes (with those of its
	 * constraints), the sequences owned by its columns, and its row and array
	 * types; each needs a free name in the archive schema.
	 */
	/**
	 * Reads, in one query: the kind of the default partition, foreign keys whose
	 * referenced table is the partitioned table or the default partition, user row
	 * triggers ({@code tgtype & 1}, not {@code tgisinternal}) and rules other than
	 * {@code _RETURN} of either, the publications of either (all tables, the
	 * table, and from PostgreSQL 15 its schema), whether one of them publishes
	 * deletes while the default partition has no replica identity (a primary key
	 * with {@code DEFAULT}, the index with {@code USING INDEX}, or {@code FULL}),
	 * and the columns of the partitioned table without generated columns (from
	 * PostgreSQL 12).
	 */
	@Override
	public DefaultPartitionRows.Facts readDefaultPartition(Connection connection, String parentSchemaName,
			String parentName, String schemaName, String name) throws SQLException {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		String schemaPublications = major >= 15
				? " OR pb.oid IN (SELECT pn.pnpubid FROM pg_catalog.pg_publication_namespace pn WHERE pn.pnnspid IN (p.relnamespace, d.relnamespace))"
				: "";
		String generated = major >= 12 ? " AND a.attgenerated = ''" : "";
		String published = "pb.puballtables"
				+ " OR pb.oid IN (SELECT pr.prpubid FROM pg_catalog.pg_publication_rel pr WHERE pr.prrelid IN (p.oid, d.oid))"
				+ schemaPublications;
		String sql = "WITH p AS (SELECT c.oid, c.relnamespace FROM pg_catalog.pg_class c"
				+ " JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = ? AND c.relname = ?),"
				+ " d AS (SELECT c.oid, c.relkind, c.relnamespace, c.relreplident FROM pg_catalog.pg_class c"
				+ " JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = ? AND c.relname = ?)"
				+ " SELECT d.oid, d.relkind::text,"
				+ " ARRAY(SELECT f.conrelid::regclass::text || '.' || f.conname FROM pg_catalog.pg_constraint f"
				+ " WHERE f.contype = 'f' AND f.confrelid IN (p.oid, d.oid) ORDER BY 1),"
				+ " ARRAY(SELECT t.tgrelid::regclass::text || '.' || t.tgname FROM pg_catalog.pg_trigger t"
				+ " WHERE t.tgrelid IN (p.oid, d.oid) AND NOT t.tgisinternal AND (t.tgtype & 1) = 1 ORDER BY 1),"
				+ " ARRAY(SELECT r.ev_class::regclass::text || '.' || r.rulename FROM pg_catalog.pg_rewrite r"
				+ " WHERE r.ev_class IN (p.oid, d.oid) AND r.rulename <> '_RETURN' ORDER BY 1),"
				+ " ARRAY(SELECT pb.pubname::text FROM pg_catalog.pg_publication pb WHERE " + published + " ORDER BY 1),"
				+ " ARRAY(SELECT a.attname::text FROM pg_catalog.pg_attribute a WHERE a.attrelid = p.oid AND a.attnum > 0"
				+ " AND NOT a.attisdropped" + generated + " ORDER BY a.attnum),"
				+ " EXISTS (SELECT 1 FROM pg_catalog.pg_publication pb WHERE pb.pubdelete AND (" + published + "))"
				+ " AND NOT (d.relreplident = 'f' OR EXISTS (SELECT 1 FROM pg_catalog.pg_index x WHERE x.indrelid = d.oid"
				+ " AND (d.relreplident = 'd' AND x.indisprimary OR d.relreplident = 'i' AND x.indisreplident)))"
				+ " FROM p, d";
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, parentSchemaName);
			statement.setString(2, parentName);
			statement.setString(3, schemaName);
			statement.setString(4, name);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					throw new SQLException("The table or its default partition is not found: " + parentSchemaName + "."
							+ parentName + ", " + schemaName + "." + name);
				}
				return new DefaultPartitionRows.Facts(rs.getLong(1), "r".equals(rs.getString(2)), strings(rs, 3),
						strings(rs, 4), strings(rs, 5), strings(rs, 6), strings(rs, 7), rs.getBoolean(8));
			}
		}
	}

	private static List<String> strings(ResultSet rs, int index) throws SQLException {
		java.sql.Array array = rs.getArray(index);
		if (array == null) {
			return List.of();
		}
		try {
			List<String> result = new ArrayList<>();
			for (Object value : (Object[]) array.getArray()) {
				result.add(String.valueOf(value));
			}
			return result;
		} finally {
			array.free();
		}
	}

	@Override
	public ArchiveCheck checkArchive(Connection connection, long tableId, String schemaName) throws SQLException {
		Long schemaId = null;
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT oid FROM pg_catalog.pg_namespace WHERE nspname = ?")) {
			statement.setString(1, schemaName);
			try (ResultSet rs = statement.executeQuery()) {
				if (rs.next()) {
					schemaId = rs.getLong(1);
				}
			}
		}
		if (schemaId == null) {
			return new ArchiveCheck(false, List.of());
		}
		List<String> conflicts = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement("WITH moving AS ("
				+ "SELECT c.relname AS name FROM pg_catalog.pg_class c WHERE c.oid = ? "
				+ "UNION SELECT ic.relname FROM pg_catalog.pg_index x "
				+ "JOIN pg_catalog.pg_class ic ON ic.oid = x.indexrelid WHERE x.indrelid = ? "
				+ "UNION SELECT s.relname FROM pg_catalog.pg_depend d JOIN pg_catalog.pg_class s ON s.oid = d.objid "
				+ "WHERE d.classid = 'pg_catalog.pg_class'::regclass AND d.refclassid = 'pg_catalog.pg_class'::regclass "
				+ "AND d.refobjid = ? AND s.relkind = 'S' AND d.deptype IN ('a', 'i')), "
				+ "types AS (SELECT t.typname AS name FROM pg_catalog.pg_type t WHERE t.typrelid = ? "
				+ "UNION SELECT a.typname FROM pg_catalog.pg_type t JOIN pg_catalog.pg_type a ON a.oid = t.typarray "
				+ "WHERE t.typrelid = ?) "
				+ "SELECT 'relation', c.relname FROM pg_catalog.pg_class c "
				+ "WHERE c.relnamespace = ? AND c.relname IN (SELECT name FROM moving) "
				+ "UNION ALL SELECT 'type', t.typname FROM pg_catalog.pg_type t "
				+ "WHERE t.typnamespace = ? AND t.typname IN (SELECT name FROM types) ORDER BY 1, 2")) {
			for (int i = 1; i <= 5; i++) {
				statement.setLong(i, tableId);
			}
			statement.setLong(6, schemaId);
			statement.setLong(7, schemaId);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					conflicts.add(rs.getString(1) + " " + rs.getString(2));
				}
			}
		}
		return new ArchiveCheck(true, conflicts);
	}

	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("LOCK TABLE " + quote(schemaName) + "." + quote(tableName) + " IN ACCESS EXCLUSIVE MODE");
		}
	}

	/**
	 * sqlapp asks for the privileges of the table owner, although PostgreSQL also
	 * lets the owner of the schema drop a table, USAGE on the schema of the table,
	 * and CREATE on the archive schema for a move.
	 */
	@Override
	public PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		Savepoint savepoint = connection.getAutoCommit() ? null : connection.setSavepoint();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT pg_catalog.pg_has_role(current_user, c.relowner, 'USAGE'), "
						+ "pg_catalog.has_schema_privilege(c.relnamespace, 'USAGE'), "
						+ "(SELECT pg_catalog.has_schema_privilege(n.oid, 'CREATE') FROM pg_catalog.pg_namespace n "
						+ "WHERE n.nspname = ?), n.nspname, c.relname "
						+ "FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
						+ "WHERE c.oid = ?")) {
			statement.setString(1, archiveSchemaName == null ? "" : archiveSchemaName);
			statement.setLong(2, tableId);
			PermissionCheck result;
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					result = new PermissionCheck(PermissionCheck.Result.UNKNOWN,
							"The table with the identifier " + tableId + " is not found");
				} else {
					String table = rs.getString(4) + "." + rs.getString(5);
					if (!rs.getBoolean(1)) {
						result = new PermissionCheck(PermissionCheck.Result.DENIED,
								"The user does not have the privileges of the owner of " + table + " without SET ROLE");
					} else if (!rs.getBoolean(2)) {
						result = new PermissionCheck(PermissionCheck.Result.DENIED,
								"The user does not have USAGE on the schema " + rs.getString(4));
					} else if (archiveSchemaName != null && !rs.getBoolean(3)) {
						result = new PermissionCheck(PermissionCheck.Result.DENIED,
								"The user cannot create tables in the archive schema " + archiveSchemaName);
					} else {
						result = PermissionCheck.granted();
					}
				}
			}
			if (savepoint != null) {
				connection.releaseSavepoint(savepoint);
			}
			return result;
		} catch (SQLException e) {
			if (savepoint != null) {
				connection.rollback(savepoint);
			}
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN,
					"Permissions cannot be checked: " + e.getMessage());
		}
	}

	/** Quotes an identifier as PostgreSQL does, always. */
	static String quote(String identifier) {
		return '"' + identifier.replace("\"", "\"\"") + '"';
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
	 *
	 * @param connection connection
	 * @param sql        a query of one value
	 * @return the value, or {@code null}
	 */
	protected static String queryQuietly(Connection connection, String sql) {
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
