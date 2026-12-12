package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.Postgres150;
import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionApplySupport.PermissionCheck;

class PostgresPartitionApplySupportTest {

	private final PostgresPartitionApplySupport support = new PostgresPartitionApplySupport();

	private static final ParentTableIdentity EVENTS = new ParentTableIdentity(4294967295L, "public", "events");

	/** A row answer, or an error to throw. */
	private record Answer(Object[] row, SQLException error) {
		static Answer row(Object... values) {
			return new Answer(values, null);
		}

		static Answer none() {
			return new Answer(null, null);
		}

		static Answer error(String state) {
			return new Answer(null, new SQLException("error " + state, state));
		}
	}

	/**
	 * A connection that answers each query by its SQL and parameters, and logs what
	 * it did.
	 */
	private static final class Scripted {
		final List<String> log = new ArrayList<>();
		final BiFunction<String, List<Object>, Answer> answers;
		boolean autoCommit = false;
		int majorVersion = 18;

		Scripted(BiFunction<String, List<Object>, Answer> answers) {
			this.answers = answers;
		}

		Connection connection() {
			return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
					(proxy, method, args) -> switch (method.getName()) {
					case "getAutoCommit" -> autoCommit;
					case "setSavepoint" -> {
						log.add("savepoint");
						yield (Savepoint) Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { Savepoint.class }, (p, m, a) -> null);
					}
					case "rollback" -> {
						log.add(args == null ? "rollback" : "rollback to savepoint");
						yield null;
					}
					case "releaseSavepoint" -> {
						log.add("release savepoint");
						yield null;
					}
					case "prepareStatement" -> statement((String) args[0]);
					case "getMetaData" ->
						(java.sql.DatabaseMetaData) Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { java.sql.DatabaseMetaData.class }, (p, m, a) -> {
									if (m.getName().equals("getDatabaseMajorVersion")) {
										return majorVersion;
									}
									throw new UnsupportedOperationException(m.getName());
								});
					default -> throw new UnsupportedOperationException(method.getName());
					});
		}

		private PreparedStatement statement(String sql) {
			List<Object> parameters = new ArrayList<>();
			return (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { PreparedStatement.class }, (proxy, method, args) -> switch (method.getName()) {
					case "setString", "setInt", "setLong" -> {
						parameters.add(args[1]);
						yield null;
					}
					case "close" -> null;
					case "executeQuery" -> {
						log.add(sql + " " + parameters);
						Answer answer = answers.apply(sql, parameters);
						if (answer.error() != null) {
							throw answer.error();
						}
						yield resultSet(answer.row());
					}
					default -> throw new UnsupportedOperationException(method.getName());
					});
		}

		private ResultSet resultSet(Object[] row) {
			boolean[] read = { false };
			Object[] last = { null };
			return (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { ResultSet.class },
					(proxy, method, args) -> switch (method.getName()) {
					case "next" -> {
						boolean has = row != null && !read[0];
						read[0] = true;
						yield has;
					}
					case "getString" -> {
						last[0] = row[(Integer) args[0] - 1];
						yield last[0] == null ? null : String.valueOf(last[0]);
					}
					case "getLong" -> {
						last[0] = row[(Integer) args[0] - 1];
						yield last[0] == null ? 0L : ((Number) last[0]).longValue();
					}
					case "getBoolean" -> {
						last[0] = row[(Integer) args[0] - 1];
						yield last[0] != null && (Boolean) last[0];
					}
					case "wasNull" -> last[0] == null;
					case "close" -> null;
					default -> throw new UnsupportedOperationException(method.getName());
					});
		}
	}

	@Test
	void convertsOidsToLockKeysOneToOne() {
		assertEquals(0, PostgresPartitionApplySupport.lockKey(0));
		assertEquals(2147483647, PostgresPartitionApplySupport.lockKey(2147483647L));
		assertEquals(-2147483648, PostgresPartitionApplySupport.lockKey(2147483648L));
		assertEquals(-1, PostgresPartitionApplySupport.lockKey(4294967295L));
		assertThrows(IllegalArgumentException.class, () -> PostgresPartitionApplySupport.lockKey(-1));
		assertThrows(IllegalArgumentException.class, () -> PostgresPartitionApplySupport.lockKey(4294967296L));
		assertEquals(0x53514C50, PostgresPartitionApplySupport.LOCK_KEY);
	}

	@Test
	void takesTheRunLockWithoutWaiting() throws SQLException {
		Scripted scripted = new Scripted((sql, p) -> Answer.row(Boolean.TRUE));
		assertTrue(support.tryLock(scripted.connection(), EVENTS));
		assertEquals(List.of("SELECT pg_try_advisory_xact_lock(?, ?) [1397836880, -1]"), scripted.log);
		Scripted held = new Scripted((sql, p) -> Answer.row(Boolean.FALSE));
		assertFalse(support.tryLock(held.connection(), EVENTS));
	}

	@Test
	void setsTheTimeoutsForTheTransaction() throws SQLException {
		Scripted scripted = new Scripted((sql, p) -> Answer.row("x"));
		support.setTimeouts(scripted.connection(), Duration.ofSeconds(3), Duration.ofSeconds(30));
		assertEquals(List.of("SELECT set_config(?, ?, true) [lock_timeout, 3000ms]",
				"SELECT set_config(?, ?, true) [statement_timeout, 30000ms]"), scripted.log);
	}

	@Test
	void neverTurnsAPositiveTimeIntoNoLimit() throws SQLException {
		assertEquals(1, PostgresPartitionApplySupport.millis(Duration.ofNanos(1)));
		assertEquals(2, PostgresPartitionApplySupport.millis(Duration.ofNanos(1_500_000)));
		assertEquals(3000, PostgresPartitionApplySupport.millis(Duration.ofSeconds(3)));
		assertThrows(IllegalArgumentException.class, () -> PostgresPartitionApplySupport.millis(Duration.ZERO));
		Scripted scripted = new Scripted((sql, p) -> Answer.row("x"));
		support.setTimeouts(scripted.connection(), Duration.ofNanos(1), Duration.ofNanos(1));
		assertEquals(List.of("SELECT set_config(?, ?, true) [lock_timeout, 1ms]",
				"SELECT set_config(?, ?, true) [statement_timeout, 1ms]"), scripted.log);
	}

	@Test
	void identifiesTheDatabaseAndKeepsTheTransactionWhenAPartCannotBeRead() {
		Scripted scripted = new Scripted((sql, p) -> {
			if (sql.contains("pg_control_system")) {
				return Answer.error("42501");
			}
			if (sql.contains("pg_database")) {
				return Answer.row("16384");
			}
			return Answer.row("app");
		});
		DatabaseIdentity identity = support.identify(scripted.connection());
		assertEquals(new DatabaseIdentity(null, "16384", "app"), identity);
		assertFalse(identity.isComplete());
		assertTrue(scripted.log.contains("rollback to savepoint"));
		Scripted full = new Scripted((sql, p) -> Answer.row(sql.contains("pg_control_system") ? "7300000000000000001"
				: sql.contains("pg_database") ? "16384" : "app"));
		assertTrue(support.identify(full.connection()).isComplete());
	}

	@Test
	void resolvesPartitionedTablesOnly() throws SQLException {
		Scripted scripted = new Scripted((sql, p) -> p.get(1).equals("events") ? Answer.row(16400L) : Answer.none());
		assertEquals(new ParentTableIdentity(16400, "public", "events"),
				support.resolveParent(scripted.connection(), "public", "events"));
		assertTrue(scripted.log.getFirst().contains("c.relkind = 'p'"));
		assertNull(support.resolveParent(scripted.connection(), "public", "other"));
		assertNull(support.resolveParent(scripted.connection(), null, "events"));
	}

	@Test
	void waitsForTheRunLockAndPutsTheLockTimeoutBack() throws SQLException {
		Scripted scripted = new Scripted((sql, p) -> Answer.row(sql.contains("current_setting") ? "3s" : "x"));
		assertTrue(support.lock(scripted.connection(), EVENTS, Duration.ofSeconds(30)));
		assertEquals(List.of("SELECT current_setting('lock_timeout') []", "savepoint",
				"SELECT set_config(?, ?, true) [lock_timeout, 30000ms]",
				"SELECT pg_advisory_xact_lock(?, ?) [1397836880, -1]", "release savepoint",
				"SELECT set_config('lock_timeout', ?, true) [3s]"), scripted.log);
	}

	@Test
	void givesUpTheRunLockAfterTheWait() throws SQLException {
		Scripted scripted = new Scripted(
				(sql, p) -> sql.contains("pg_advisory_xact_lock") ? Answer.error("55P03") : Answer.row("3s"));
		assertFalse(support.lock(scripted.connection(), EVENTS, Duration.ofSeconds(30)));
		// the wait setting is made inside the savepoint, so rolling back to it puts
		// lock_timeout back
		assertEquals(List.of("SELECT current_setting('lock_timeout') []", "savepoint",
				"SELECT set_config(?, ?, true) [lock_timeout, 30000ms]",
				"SELECT pg_advisory_xact_lock(?, ?) [1397836880, -1]", "rollback to savepoint"), scripted.log);
		Scripted broken = new Scripted(
				(sql, p) -> sql.contains("pg_advisory_xact_lock") ? Answer.error("08006") : Answer.row("3s"));
		assertThrows(SQLException.class, () -> support.lock(broken.connection(), EVENTS, Duration.ofSeconds(30)));
	}

	private PermissionCheck permissions(Answer answer) throws SQLException {
		return support.checkPermissions(new Scripted((sql, p) -> answer).connection(), EVENTS, "public");
	}

	@Test
	void checksTheOwnerPrivilegesAndTheSchemaPrivilege() throws SQLException {
		assertEquals(PermissionCheck.Result.GRANTED, permissions(Answer.row(Boolean.TRUE, Boolean.TRUE)).result());
		PermissionCheck notOwner = permissions(Answer.row(Boolean.FALSE, Boolean.TRUE));
		assertEquals(PermissionCheck.Result.DENIED, notOwner.result());
		assertTrue(notOwner.message().contains("without SET ROLE"), notOwner.message());
		PermissionCheck noCreate = permissions(Answer.row(Boolean.TRUE, Boolean.FALSE));
		assertEquals(PermissionCheck.Result.DENIED, noCreate.result());
		PermissionCheck noSchema = permissions(Answer.row(Boolean.TRUE, null));
		assertEquals(PermissionCheck.Result.DENIED, noSchema.result());
		assertTrue(noSchema.message().contains("schema is not found"), noSchema.message());
		assertEquals(PermissionCheck.Result.UNKNOWN, permissions(Answer.none()).result());
		Scripted failing = new Scripted((sql, p) -> Answer.error("42501"));
		assertEquals(PermissionCheck.Result.UNKNOWN,
				support.checkPermissions(failing.connection(), EVENTS, "public").result());
		assertTrue(failing.log.contains("rollback to savepoint"));
		Scripted query = new Scripted((sql, p) -> Answer.row(Boolean.TRUE, Boolean.TRUE));
		support.checkPermissions(query.connection(), EVENTS, "public");
		assertTrue(query.log.get(1).contains("pg_has_role(current_user, c.relowner, 'USAGE')"));
		assertTrue(query.log.get(1).contains("has_schema_privilege(n.oid, 'CREATE')"));
	}

	@Test
	void checksTheSchemaUsageToDetach() throws SQLException {
		Scripted query = new Scripted((sql, p) -> Answer.row(Boolean.TRUE, Boolean.TRUE));
		assertEquals(PermissionCheck.Result.GRANTED,
				support.checkDetachPermissions(query.connection(), EVENTS, "archive").result());
		assertTrue(query.log.get(1).contains("has_schema_privilege(n.oid, 'USAGE')"), query.log.toString());
		Scripted noUsage = new Scripted((sql, p) -> Answer.row(Boolean.TRUE, Boolean.FALSE));
		PermissionCheck denied = support.checkDetachPermissions(noUsage.connection(), EVENTS, "archive");
		assertEquals(PermissionCheck.Result.DENIED, denied.result());
		assertTrue(denied.message().contains("USAGE on the schema archive"), denied.message());
	}

	private PartitionApplySupport.PartitionState state(int major, Object... row) throws SQLException {
		Scripted query = new Scripted((sql, p) -> row.length == 0 ? Answer.none() : Answer.row(row));
		query.majorVersion = major;
		PartitionApplySupport.PartitionState state = support.partitionState(query.connection(), EVENTS, "public",
				"events_p202601");
		assertEquals(major >= 14, query.log.getFirst().contains("inhdetachpending"), query.log.toString());
		return state;
	}

	@Test
	void readsTheStateOfAPartition() throws SQLException {
		long parent = EVENTS.id();
		assertEquals(new PartitionApplySupport.PartitionState(5L, PartitionApplySupport.PartitionState.Kind.ATTACHED),
				state(18, 5L, Boolean.TRUE, "r", parent, Boolean.FALSE));
		assertEquals(PartitionApplySupport.PartitionState.Kind.DETACH_PENDING,
				state(18, 5L, Boolean.TRUE, "r", parent, Boolean.TRUE).kind());
		assertEquals(PartitionApplySupport.PartitionState.Kind.NOT_ORDINARY,
				state(18, 5L, Boolean.TRUE, "p", parent, Boolean.FALSE).kind());
		assertEquals(PartitionApplySupport.PartitionState.Kind.NOT_ORDINARY,
				state(13, 5L, Boolean.TRUE, "f", parent, Boolean.FALSE).kind());
		assertEquals(PartitionApplySupport.PartitionState.Kind.OTHER_PARENT,
				state(18, 5L, Boolean.TRUE, "r", 7L, Boolean.FALSE).kind());
		assertEquals(PartitionApplySupport.PartitionState.Kind.DETACHED,
				state(10, 5L, Boolean.FALSE, "r", null, Boolean.FALSE).kind());
		assertEquals(PartitionApplySupport.PartitionState.Kind.MISSING, state(18).kind());
	}

	@Test
	void classifiesFailures() {
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("x", "55P03")));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("x", "57014")));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("x", "08006")));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("x", "57P01")));
		assertEquals(FailureKind.DDL_ERROR, support.classify(new SQLException("x", "42P17")));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("x")));
	}

	@Test
	void isEnabledOnlyForTheListedDialects() {
		assertNotNull(DialectHolder.postgreSQL100.createPartitionApplySupport());
		assertNotNull(DialectHolder.postgreSQL180.createPartitionApplySupport());
		assertNull(DialectHolder.postgreSQL96.createPartitionApplySupport());
		Dialect derived = new Postgres150(() -> null) {
			private static final long serialVersionUID = 1L;
		};
		assertNull(derived.createPartitionApplySupport());
	}

	@Test
	void takesAndReleasesTheRunLockForTheSession() throws SQLException {
		Scripted query = new Scripted((sql, p) -> Answer.row(Boolean.TRUE));
		assertTrue(support.tryLockSession(query.connection(), EVENTS));
		assertTrue(support.unlockSession(query.connection(), EVENTS));
		assertTrue(query.log.get(0).startsWith("SELECT pg_catalog.pg_try_advisory_lock(?, ?) [1397836880, -1]"),
				query.log.toString());
		assertTrue(query.log.get(1).startsWith("SELECT pg_catalog.pg_advisory_unlock(?, ?) [1397836880, -1]"),
				query.log.toString());
	}

	@Test
	void setsTheSessionTimeoutsAndPutsThemBack() throws SQLException {
		java.util.Map<String, String> settings = new java.util.HashMap<>(
				java.util.Map.of("lock_timeout", "0", "statement_timeout", "1min"));
		Scripted query = new Scripted((sql, p) -> {
			if (sql.contains("set_config")) {
				settings.put((String) p.get(0), (String) p.get(1));
				return Answer.row(p.get(1));
			}
			return Answer.row(settings.get((String) p.get(0)));
		});
		java.util.Map<String, String> saved = support.setSessionTimeouts(query.connection(), Duration.ofSeconds(3),
				Duration.ofMillis(1500));
		assertEquals(java.util.Map.of("lock_timeout", "0", "statement_timeout", "1min"), saved);
		assertEquals("3000ms", settings.get("lock_timeout"));
		assertEquals("1500ms", settings.get("statement_timeout"));
		assertTrue(query.log.stream().filter(l -> l.contains("set_config")).allMatch(l -> l.contains(", false)")),
				query.log.toString());
		assertTrue(support.restoreSessionSettings(query.connection(), saved));
		assertEquals("0", settings.get("lock_timeout"));
		assertEquals("1min", settings.get("statement_timeout"));
		Scripted ignored = new Scripted((sql, p) -> Answer.row("5s"));
		assertFalse(support.restoreSessionSettings(ignored.connection(), saved));
	}

	@Test
	void readsPendingDetachesFromPostgres14() throws SQLException {
		Scripted old = new Scripted((sql, p) -> Answer.row("public", "events_p202601"));
		old.majorVersion = 13;
		assertTrue(support.pendingDetaches(old.connection(), EVENTS).isEmpty());
		assertTrue(old.log.isEmpty());
		Scripted query = new Scripted((sql, p) -> Answer.row("public", "events_p202601"));
		assertEquals(java.util.List.of("public.events_p202601"), support.pendingDetaches(query.connection(), EVENTS));
		assertTrue(query.log.getFirst().contains("inhdetachpending"), query.log.toString());
	}
}
