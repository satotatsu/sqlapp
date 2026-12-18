package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionApplySupport.PermissionCheck;
import com.sqlapp.data.db.partition.PartitionApprovedPlan.ApprovedParent;
import com.sqlapp.data.db.partition.PartitionParentApplyResult.Status;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * The apply flow against an in-memory database: a fake dialect, connection,
 * database operations and recorder share one {@link World}.
 */
class PartitionApplierTest {

	private static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");
	private static final DatabaseIdentity IDENTITY = new DatabaseIdentity("7300000000000000001", "16384", "app");

	/** The database: partitions are [lower, upper) dates of a parent. */
	static final class World {
		final Map<String, Long> parents = new LinkedHashMap<>();
		final Map<String, List<String[]>> committed = new HashMap<>();
		final List<String[]> pending = new ArrayList<>();
		final List<String> executed = new ArrayList<>();
		final List<String> events = new ArrayList<>();
		DatabaseIdentity identity = IDENTITY;
		IdentifierLimit identifierLimit = IdentifierLimit.characters(63);
		boolean lockedByOther;
		boolean lockedDuringVerification;
		PermissionCheck permission = PermissionCheck.granted();
		String failExecuteContaining;
		String failExecuteState;
		boolean failCommit;
		boolean commitAppliesAnyway;
		boolean replaceParentAfterLock;
		Runnable beforeSecondLoad;
		int loads;
		String failRecordAt;
		boolean failRollback;
		boolean startInTransaction;
		Exception failFirstLoad;
		RuntimeException failSecondLoad;
		boolean abortFails;
		boolean closedAfterFailedAbort;
		DataType keyType = DataType.DATE;
		boolean storeUtc;
		boolean detachSupported = true;
		final Map<String, Long> oids = new HashMap<>();
		final Map<String, String> detached = new HashMap<>();
		final Map<String, PartitionApplySupport.PartitionState> stateOverride = new HashMap<>();
		PermissionCheck detachPermission = PermissionCheck.granted();
		Instant databaseTime = NOW;
		boolean failDetachCommit;
		boolean detachCommitAppliesAnyway;
		final List<String> pendingDetaches = new ArrayList<>();
		boolean sessionLockedByOther;
		boolean restoreFails;
		/** A concurrent detach that fails leaves the partition pending. */
		boolean failLeavesPending;
		final List<PartitionDetachRecords.StartedDetach> records = new ArrayList<>();
		final List<String> recordProblems = new ArrayList<>();
		/** Ordinary tables by OID: schema and name, and a third value for a partition. */
		final Map<Long, String[]> standalone = new LinkedHashMap<>();
		final List<PartitionDetachRecords.DetachedTable> detachedRecords = new ArrayList<>();
		final List<PartitionDetachRecords.RetireEvent> retireEvents = new ArrayList<>();
		final List<String> historyProblems = new ArrayList<>();
		boolean archiveSchemaExists = true;
		final List<String> archiveConflicts = new ArrayList<>();
		PermissionCheck retirePermission = PermissionCheck.granted();
		boolean failLockTable;
		Runnable onLockTable;
		String applyProblem;
		/** Each CREATE commits on its own, as on MySQL. */
		boolean createCommitsItself;

		long oid(String name) {
			return oids.computeIfAbsent(name, n -> 1000L + oids.size());
		}

		World parent(String name, long oid) {
			parents.put(name, oid);
			committed.put(name, new ArrayList<>());
			return this;
		}

		World partition(String parent, String name, String lower, String upper) {
			committed.get(parent).add(new String[] { name, lower, upper });
			return this;
		}

		List<String> names(String parent) {
			return committed.get(parent).stream().map(p -> p[0]).toList();
		}
	}

	private static Dialect dialect(World world) {
		return new Dialect(() -> null) {
			private static final long serialVersionUID = 1L;

			@Override
			public PartitionDdlFactory createPartitionDdlFactory() {
				return new PartitionDdlFactory() {
					@Override
					public Set<PartitionOperation> supportedOperations() {
						return world.detachSupported
								? EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.DETACH,
										PartitionOperation.DETACH_CONCURRENTLY, PartitionOperation.ARCHIVE_TABLE,
										PartitionOperation.DROP_TABLE)
								: EnumSet.of(PartitionOperation.CREATE_RANGE);
					}

					@Override
					public List<SqlOperation> archiveTable(Table table, String schemaName) {
						return List.of(new SqlOperation(
								"ARCHIVE " + table.getSchemaName() + "." + table.getName() + " " + schemaName,
								SqlType.ALTER));
					}

					@Override
					public List<SqlOperation> dropTable(Table table) {
						return List.of(new SqlOperation("DROPTABLE " + table.getSchemaName() + "." + table.getName(),
								SqlType.DROP));
					}

					@Override
					public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
						return List.of(new SqlOperation(
								"CREATE " + parent.getName() + " " + partition.getName() + " "
										+ bound.lower().get(0).value() + " " + bound.upper().get(0).value(),
								SqlType.ADD_PARTITION));
					}

					@Override
					public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
						return List.of(new SqlOperation("DETACH " + parent.getName() + " " + partition.getName()
								+ (mode == DetachMode.NORMAL ? "" : " " + mode), SqlType.ALTER));
					}

					@Override
					public boolean requiresNoTransaction(DetachMode mode) {
						return mode != DetachMode.NORMAL;
					}

					@Override
					public boolean isCreateTransactional() {
						return !world.createCommitsItself;
					}
				};
			}

			@Override
			public PartitionInspector createPartitionInspector() {
				return new PartitionInspector() {
					@Override
					public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
						List<ExistingPartition> result = new ArrayList<>();
						for (Table table : tables) {
							if (table.getPartitionParent() != null
									&& table.getPartitionParent().getTableName().equals(parent.getName())) {
								result.add(new ExistingPartition("public", table.getName(), PartitionBound.range(
										List.of(PartitionBoundValue.of(table.getPartitionParent().getLowValue())),
										List.of(PartitionBoundValue.of(table.getPartitionParent().getHighValue())),
										table.getPartitionParent().getLowValue()), ExistingPartition.Kind.TABLE,
										world.pendingDetaches.contains("public." + table.getName())));
							}
						}
						return result;
					}

					@Override
					public PartitionEnvironment observe(Connection connection) {
						return new PartitionEnvironment("Fake", "1.0", world.identifierLimit);
					}
				};
			}

			@Override
			public PartitionApplySupport createPartitionApplySupport() {
				return new FakeSupport(world);
			}
		};
	}

	static final class FakeSupport implements PartitionApplySupport {
		final World world;
		int resolves;

		FakeSupport(World world) {
			this.world = world;
		}

		@Override
		public DatabaseIdentity identify(Connection connection) {
			return world.identity;
		}

		@Override
		public String applyProblem(Connection connection) {
			return world.applyProblem;
		}

		@Override
		public ParentTableIdentity resolveParent(Connection connection, String schemaName, String tableName) {
			Long oid = world.parents.get(tableName);
			if (oid == null) {
				return null;
			}
			if (world.replaceParentAfterLock && resolves++ > 0) {
				oid = oid + 1;
			}
			return new ParentTableIdentity(oid, schemaName, tableName);
		}

		@Override
		public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) {
			world.events.add("timeouts " + lockTimeout + " " + statementTimeout);
		}

		@Override
		public boolean tryLock(Connection connection, ParentTableIdentity parent) {
			world.events.add("tryLock " + parent.tableName());
			return !world.lockedByOther;
		}

		@Override
		public boolean lock(Connection connection, ParentTableIdentity parent, Duration wait) {
			world.events.add("lock " + parent.tableName() + " " + wait);
			return !world.lockedDuringVerification;
		}

		@Override
		public PermissionCheck checkPermissions(Connection connection, ParentTableIdentity parent, String schema) {
			return world.permission;
		}

		@Override
		public PermissionCheck checkDetachPermissions(Connection connection, ParentTableIdentity parent,
				String schema) {
			world.events.add("detach permissions " + schema);
			return world.detachPermission;
		}

		@Override
		public List<String> pendingDetaches(Connection connection, ParentTableIdentity parent) {
			return List.copyOf(world.pendingDetaches);
		}

		@Override
		public boolean tryLockSession(Connection connection, ParentTableIdentity parent) {
			world.events.add("tryLockSession " + parent.tableName());
			return !world.sessionLockedByOther;
		}

		@Override
		public boolean unlockSession(Connection connection, ParentTableIdentity parent) {
			world.events.add("unlockSession " + parent.tableName());
			return true;
		}

		@Override
		public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
				Duration statementTimeout) {
			world.events.add("session timeouts " + lockTimeout + " " + statementTimeout);
			return Map.of("lock_timeout", "0", "statement_timeout", "0");
		}

		@Override
		public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) {
			world.events.add("restore " + new java.util.TreeMap<>(settings));
			return !world.restoreFails;
		}

		@Override
		public Instant currentTime(Connection connection) {
			world.events.add("clock");
			return world.databaseTime;
		}

		@Override
		public PartitionState partitionState(Connection connection, ParentTableIdentity parent, String schemaName,
				String tableName) {
			if (world.stateOverride.containsKey(tableName)) {
				return world.stateOverride.get(tableName);
			}
			if (world.pendingDetaches.contains("public." + tableName)) {
				return new PartitionState(world.oid(tableName), PartitionState.Kind.DETACH_PENDING);
			}
			if (world.names(parent.tableName()).contains(tableName)) {
				return new PartitionState(world.oid(tableName), PartitionState.Kind.ATTACHED);
			}
			if (world.detached.containsKey(tableName)) {
				return new PartitionState(world.oid(tableName), PartitionState.Kind.DETACHED);
			}
			return PartitionState.missing();
		}

		@Override
		public Map<Long, TableState> tablesById(Connection connection, Collection<Long> ids) {
			world.events.add("tablesById " + ids);
			Map<Long, TableState> result = new LinkedHashMap<>();
			for (Long id : ids) {
				String[] table = world.standalone.get(id);
				if (table != null) {
					result.put(id, new TableState(id, table[0], table[1], true, table.length > 2, false));
				}
			}
			return result;
		}

		@Override
		public ArchiveCheck checkArchive(Connection connection, long tableId, String schemaName) {
			world.events.add("checkArchive " + tableId + " " + schemaName);
			return new ArchiveCheck(world.archiveSchemaExists, world.archiveConflicts);
		}

		@Override
		public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
			world.events.add("lockTable " + schemaName + "." + tableName);
			if (world.failLockTable) {
				throw new SQLException("lock timeout", "55P03");
			}
			if (world.onLockTable != null) {
				world.onLockTable.run();
			}
		}

		@Override
		public PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName) {
			world.events.add("retire permissions " + tableId + " " + archiveSchemaName);
			return world.retirePermission;
		}

		@Override
		public FailureKind classify(SQLException e) {
			String state = String.valueOf(e.getSQLState());
			if (state.equals("55P03")) {
				return FailureKind.LOCK_TIMEOUT;
			}
			if (state.equals("57014")) {
				return FailureKind.STATEMENT_TIMEOUT;
			}
			if (state.startsWith("08")) {
				return FailureKind.CONNECTION;
			}
			return FailureKind.DDL_ERROR;
		}
	}

	/**
	 * A connection that behaves like JDBC: turning auto commit on commits an open
	 * transaction, and abort ends the session without commit. A failed commit
	 * leaves the transaction open unless it was applied.
	 */
	private static Connection connection(World world) {
		return connection(world, "main");
	}

	private static Connection connection(World world, String name) {
		boolean[] autoCommit = { !world.startInTransaction };
		boolean[] aborted = { false };
		boolean[] closed = { false };
		return (Connection) Proxy.newProxyInstance(PartitionApplierTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("close")) {
						world.events.add("close " + name);
						closed[0] = true;
						return null;
					}
					if (method.getName().equals("isClosed")) {
						return closed[0] || aborted[0];
					}
					if (aborted[0]) {
						throw new SQLException("connection aborted", "08003");
					}
					switch (method.getName()) {
					case "getAutoCommit":
						return autoCommit[0];
					case "setAutoCommit":
						if ((Boolean) args[0] && !autoCommit[0] && !world.pending.isEmpty()) {
							world.events.add("implicit commit");
							applyPending(world);
						}
						autoCommit[0] = (Boolean) args[0];
						return null;
					case "abort":
						world.events.add("abort");
						if (world.abortFails) {
							if (world.closedAfterFailedAbort) {
								world.pending.clear();
								closed[0] = true;
							}
							throw new SQLException("abort is not supported", "0A000");
						}
						world.pending.clear();
						aborted[0] = true;
						return null;
					case "rollback":
						if (world.failRollback) {
							throw new SQLException("connection lost during rollback", "08006");
						}
						world.pending.clear();
						return null;
					case "commit":
						if (world.failDetachCommit && world.pending.stream().anyMatch(p -> p[0].equals("DETACH"))) {
							if (world.detachCommitAppliesAnyway) {
								applyPending(world);
							}
							throw new SQLException("connection lost during commit", "08006");
						}
						if (world.failCommit) {
							if (world.commitAppliesAnyway) {
								applyPending(world);
							}
							throw new SQLException("connection lost during commit", "08006");
						}
						applyPending(world);
						return null;
					case "createStatement":
						return statement(world, autoCommit);
					default:
						throw new UnsupportedOperationException(method.getName());
					}
				});
	}

	private static void applyPending(World world) {
		for (String[] p : world.pending) {
			if (p[0].equals("ARCHIVE") || p[0].equals("DROPTABLE")) {
				Long id = world.standalone.entrySet().stream()
						.filter(e -> (e.getValue()[0] + "." + e.getValue()[1]).equals(p[1])).map(Map.Entry::getKey)
						.findFirst().orElseThrow();
				if (p[0].equals("ARCHIVE")) {
					world.standalone.put(id, new String[] { p[2], world.standalone.get(id)[1] });
				} else {
					world.standalone.remove(id);
				}
				continue;
			}
			if (p[0].equals("DETACH")) {
				world.committed.get(p[1]).removeIf(c -> c[0].equals(p[2]));
				world.detached.put(p[2], p[1]);
				world.pendingDetaches.remove("public." + p[2]);
				continue;
			}
			world.committed.get(p[0]).add(new String[] { p[1], stored(world, p[2]), stored(world, p[3]) });
		}
		world.pending.clear();
	}

	/**
	 * Bounds of date-times with offsets are read back in UTC, as with a UTC
	 * session.
	 */
	private static String stored(World world, String value) {
		if (!world.storeUtc) {
			return value;
		}
		return java.time.OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC)
				.format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")) + "+00";
	}

	private static Statement statement(World world, boolean[] autoCommit) {
		return (Statement) Proxy.newProxyInstance(PartitionApplierTest.class.getClassLoader(),
				new Class<?>[] { Statement.class }, (proxy, method, args) -> {
					switch (method.getName()) {
					case "execute":
						String sql = (String) args[0];
						if (world.failExecuteContaining != null && sql.contains(world.failExecuteContaining)) {
							if (world.failLeavesPending) {
								String[] parts = sql.split(" ");
								world.pendingDetaches.add("public." + parts[2]);
							}
							throw new SQLException("rejected", world.failExecuteState);
						}
						world.executed.add(sql);
						String[] parts = sql.split(" ");
						if (parts[0].equals("ARCHIVE") || parts[0].equals("DROPTABLE")) {
							world.pending.add(parts);
							if (autoCommit[0]) {
								applyPending(world);
							}
						} else if (parts[0].equals("DETACH")) {
							world.pending.add(new String[] { "DETACH", parts[1], parts[2] });
							if (autoCommit[0]) {
								applyPending(world);
							}
						} else {
							world.pending.add(new String[] { parts[1], parts[2], parts[3], parts[4] });
							if (world.createCommitsItself) {
								applyPending(world);
							}
						}
						return false;
					case "close":
						return null;
					default:
						throw new UnsupportedOperationException(method.getName());
					}
				});
	}

	private static PartitionCatalogLoader loader(World world) {
		return (connection, policies) -> {
			world.events.add("load");
			if (world.loads == 0 && world.failFirstLoad != null) {
				world.loads++;
				if (world.failFirstLoad instanceof SQLException e) {
					throw e;
				}
				throw (RuntimeException) world.failFirstLoad;
			}
			if (world.loads == 1 && world.failSecondLoad != null) {
				world.loads++;
				throw world.failSecondLoad;
			}
			if (world.loads++ == 1 && world.beforeSecondLoad != null) {
				world.beforeSecondLoad.run();
			}
			Catalog catalog = new Catalog();
			Schema schema = new Schema("public");
			for (String name : world.parents.keySet()) {
				Table parent = new Table(name);
				parent.getColumns().add(new Column("created").setDataType(world.keyType));
				parent.toPartitioning();
				parent.getPartitioning().setPartitioningType("RANGE");
				parent.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created"));
				schema.getTables().add(parent);
				for (String[] p : world.committed.get(name)) {
					Table child = new Table(p[0]);
					child.setSchemaName("public");
					Table parentRef = new Table(name);
					parentRef.setSchemaName("public");
					child.setPartitionParent(parentRef, p[1], p[2]);
					schema.getTables().add(child);
				}
			}
			catalog.getSchemas().add(schema);
			return catalog;
		};
	}

	static final class Recorder implements PartitionRunRecorder, PartitionDetachRecords {
		final World world;

		Recorder(World world) {
			this.world = world;
		}

		private void event(String event) throws IOException {
			world.events.add(event);
			if (event.equals(world.failRecordAt)) {
				throw new IOException("disk full");
			}
		}

		@Override
		public void start(PartitionRunInfo run) throws IOException {
			event("start");
		}

		@Override
		public void parentStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent)
				throws IOException {
			event("started " + plan.policy().id());
		}

		@Override
		public void parentFinished(PartitionRunInfo run, PartitionParentApplyResult result) throws IOException {
			event("finished " + result.policyId() + " " + result.status());
		}

		@Override
		public void expiryStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent,
				List<DetachTarget> targets) throws IOException {
			event("expiry started " + plan.policy().id() + " "
					+ targets.stream().map(t -> t.name() + "#" + t.id()).toList());
		}

		@Override
		public void finish(PartitionApplyResult result) throws IOException {
			event("finish");
		}

		@Override
		public void recoveryStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent,
				DetachTarget target, List<PartitionDetachRecords.StartedDetach> matched) throws IOException {
			event("recovery started " + plan.policy().id() + " " + target.name() + "#" + target.id() + " "
					+ matched.size());
		}

		@Override
		public Lookup find(DatabaseIdentity identity, ParentTableIdentity parent) {
			return new Lookup(world.records, world.recordProblems);
		}

		@Override
		public History history(DatabaseIdentity identity, ParentTableIdentity parent) {
			return new History(world.detachedRecords, world.retireEvents, world.historyProblems);
		}

		@Override
		public void retireStarted(PartitionRunInfo run, PartitionParentApplyResult result, ParentTableIdentity parent,
				PartitionRetirement.Operation operation) throws IOException {
			event("retire started " + operation.action() + " " + operation.qualifiedName() + "#" + operation.tableId());
		}
	}

	private static PartitionPolicy policy(String table) {
		return new PartitionPolicy(table, "public", table, PartitionInterval.MONTH, ZoneId.of("Asia/Tokyo"), 1, null,
				null);
	}

	private static PartitionApplyResult apply(World world, PartitionApplyOptions options, String... tables)
			throws SQLException {
		return apply(world, options, true, tables);
	}

	private static PartitionApplyResult apply(World world, PartitionApplyOptions options, boolean reconnect,
			String... tables) throws SQLException {
		List<PartitionPolicy> policies = java.util.Arrays.stream(tables).map(PartitionApplierTest::policy).toList();
		return apply(world, options, reconnect, policies);
	}

	private static PartitionApplyResult apply(World world, PartitionApplyOptions options, boolean reconnect,
			List<PartitionPolicy> policies) throws SQLException {
		return new PartitionApplier(Clock.fixed(NOW, ZoneOffset.UTC)).apply(connection(world),
				reconnect ? () -> connection(world, "check") : null, dialect(world), policies, options, loader(world),
				new Recorder(world));
	}

	private static PartitionApplyOptions options() {
		return PartitionApplyOptions.defaults();
	}

	private static World world() {
		return new World().parent("events", 100).partition("events", "events_p202612", "2026-12-01", "2027-01-01");
	}

	@Test
	void createsTheMissingPartitionsAndRecordsTheRun() throws SQLException {
		World world = world();
		PartitionApplyResult result = apply(world, options(), "events");
		assertEquals(Status.APPLIED, result.results().getFirst().status());
		assertEquals(List.of("CREATE events events_p202701 2027-01-01 2027-02-01"), world.executed);
		assertEquals(List.of("events_p202612", "events_p202701"), world.names("events"));
		// the timeouts are set before the first read
		assertEquals(List.of("start", "timeouts PT3S PT30S", "load", "timeouts PT3S PT30S", "tryLock events", "load",
				"started events", "finished events APPLIED", "finish"), world.events);
		assertEquals(NOW, result.run().baseTime());
		assertTrue(result.isSuccessful());
		assertEquals(PartitionApplyResult.ConnectionState.OPEN, result.connectionState());
	}

	@Test
	void doesNothingWhenNothingIsMissing() throws SQLException {
		World world = world().partition("events", "events_p202701", "2027-01-01", "2027-02-01");
		PartitionApplyResult result = apply(world, options(), "events");
		assertEquals(Status.NO_CHANGE, result.results().getFirst().status());
		assertTrue(world.executed.isEmpty());
		assertFalse(world.events.contains("tryLock events"));
		assertFalse(world.events.contains("implicit commit"));
		assertTrue(result.isSuccessful());
	}

	@Test
	void defersWhenAnotherRunHoldsTheLock() throws SQLException {
		World world = world();
		world.lockedByOther = true;
		PartitionApplyResult result = apply(world, options(), "events");
		assertEquals(Status.DEFERRED_CONCURRENT, result.results().getFirst().status());
		assertTrue(world.executed.isEmpty());
		assertFalse(result.isSuccessful());
		// the exit decision can change without changing the result
		assertTrue(result.isSuccessful(EnumSet.of(Status.APPLIED, Status.NO_CHANGE, Status.DEFERRED_CONCURRENT)));
	}

	@Test
	void rollsBackAFailedTableAndGoesOnWithTheOthers() throws SQLException {
		World world = world().parent("logs", 200);
		world.failExecuteContaining = "events_p202701";
		world.failExecuteState = "55P03";
		PartitionApplyResult result = apply(world, options(), "events", "logs");
		PartitionParentApplyResult events = result.results().get(0);
		assertEquals(Status.FAILED, events.status());
		assertEquals(FailureKind.LOCK_TIMEOUT, events.failureKind());
		assertEquals("55P03", events.sqlState());
		assertEquals(List.of("events_p202612"), world.names("events"));
		assertEquals(Status.APPLIED, result.results().get(1).status());
		assertEquals(List.of("logs_p202612", "logs_p202701"), world.names("logs"));
		assertFalse(result.isSuccessful());
	}

	@Test
	void keepsThePartitionsCreatedBeforeAnErrorWhenDdlCommitsItself() throws SQLException {
		World world = world();
		world.createCommitsItself = true;
		world.failExecuteContaining = "events_p202702";
		world.failExecuteState = "HY000";
		PartitionPolicy policy = new PartitionPolicy("events", "public", "events", PartitionInterval.MONTH,
				ZoneId.of("Asia/Tokyo"), 2, null, null);
		PartitionParentApplyResult result = apply(world, options(), true, List.of(policy)).results().getFirst();
		assertEquals(Status.FAILED, result.status());
		assertEquals(FailureKind.DDL_ERROR, result.failureKind());
		assertTrue(result.message().contains("partitions created before the error stay: events_p202701"),
				result.message());
		assertEquals(List.of("events_p202612", "events_p202701"), world.names("events"));
	}

	@Test
	void checksTheDatabaseWhenTheConnectionBreaksAndDdlCommitsItself() throws SQLException {
		World world = world();
		world.createCommitsItself = true;
		world.failExecuteContaining = "events_p202701";
		world.failExecuteState = "08S01";
		PartitionParentApplyResult result = apply(world, options(), "events").results().getFirst();
		// the statement did not run, which the check through another connection finds
		assertEquals(Status.VERIFIED_NOT_APPLIED, result.status(), result.message());
	}

	@Test
	void classifiesStatementTimeoutsAndDdlErrors() throws SQLException {
		World world = world();
		world.failExecuteContaining = "events_p202701";
		world.failExecuteState = "57014";
		assertEquals(FailureKind.STATEMENT_TIMEOUT,
				apply(world, options(), "events").results().getFirst().failureKind());
		World other = world();
		other.failExecuteContaining = "events_p202701";
		other.failExecuteState = "42P17";
		assertEquals(FailureKind.DDL_ERROR, apply(other, options(), "events").results().getFirst().failureKind());
	}

	@Test
	void doesNotApplyWithoutPermission() throws SQLException {
		World world = world();
		world.permission = new PermissionCheck(PermissionCheck.Result.DENIED, "not the owner of public.events");
		PartitionParentApplyResult result = apply(world, options(), "events").results().getFirst();
		assertEquals(Status.NOT_APPLIED, result.status());
		assertEquals("not the owner of public.events", result.message());
		assertTrue(world.executed.isEmpty());
		world.permission = new PermissionCheck(PermissionCheck.Result.UNKNOWN, null);
		assertEquals(Status.NOT_APPLIED, apply(world, options(), "events").results().getFirst().status());
	}

	@Test
	void doesNotApplyWhileAPreconditionIsUnconfirmed() throws SQLException {
		World world = world();
		world.identifierLimit = null;
		PartitionParentApplyResult result = apply(world, options(), "events").results().getFirst();
		assertEquals(Status.NOT_APPLIED, result.status());
		assertTrue(result.message().contains("identifier length limit"), result.message());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void plansAgainUnderTheLock() throws SQLException {
		World world = world();
		world.beforeSecondLoad = () -> world.partition("events", "made_by_someone", "2027-01-01", "2027-02-01");
		PartitionParentApplyResult result = apply(world, options(), "events").results().getFirst();
		assertEquals(Status.NO_CHANGE, result.status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void stopsWhenTheTableIsReplaced() throws SQLException {
		World world = world();
		world.replaceParentAfterLock = true;
		PartitionParentApplyResult result = apply(world, options(), "events").results().getFirst();
		assertEquals(Status.NOT_APPLIED, result.status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void appliesNothingWhenTheStartCannotBeRecorded() {
		World world = world();
		world.failRecordAt = "start";
		assertThrows(PartitionApplyException.class, () -> apply(world, options(), "events"));
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void stopsTheRunWhenTheStartOfATableCannotBeRecorded() throws SQLException {
		World world = world().parent("logs", 200);
		world.failRecordAt = "started events";
		PartitionApplyResult result = apply(world, options(), "events", "logs");
		assertEquals(Status.NOT_APPLIED, result.results().get(0).status());
		assertEquals(Status.NOT_APPLIED, result.results().get(1).status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void reportsAResultThatCannotBeRecordedApartFromTheDatabase() throws SQLException {
		World world = world().parent("logs", 200);
		world.failRecordAt = "finished events APPLIED";
		PartitionApplyResult result = apply(world, options(), "events", "logs");
		PartitionParentApplyResult events = result.results().get(0);
		assertEquals(Status.APPLIED, events.status());
		assertTrue(events.recordFailed());
		assertEquals(Status.NOT_APPLIED, result.results().get(1).status());
		assertFalse(result.isSuccessful());
	}

	private static PartitionApprovedPlan approve(World world) {
		return approve(world, policy("events"), false);
	}

	private static PartitionApprovedPlan approve(World world, PartitionPolicy policy, boolean withDetaches) {
		Catalog catalog;
		try {
			catalog = loader(world).load(null, List.of(policy));
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
		world.loads = 0;
		PartitionPolicyResult planned = PartitionMaintenance
				.plan(catalog, List.of(policy),
						new PartitionPlanOptions(dialect(world),
								new PartitionEnvironment("Fake", "1.0", world.identifierLimit), NOW))
				.results().getFirst();
		return new PartitionApprovedPlan(world.identity,
				List.of(new ApprovedParent("events", planned.policyFingerprint(), planned.stateFingerprint(),
						new ParentTableIdentity(world.parents.get("events"), "public", "events"),
						withDetaches ? PartitionApprovedPlan.operations(planned.plan())
								: PartitionApprovedPlan.creates(planned.plan()))));
	}

	private static PartitionApplyOptions approved(PartitionApprovedPlan plan) {
		return new PartitionApplyOptions(null, null, null, null, plan);
	}

	@Test
	void appliesAMatchingApprovedPlan() throws SQLException {
		World world = world();
		PartitionApprovedPlan plan = approve(world);
		assertEquals(Status.APPLIED, apply(world, approved(plan), "events").results().getFirst().status());
	}

	@Test
	void refusesAnApprovedPlanThatNoLongerMatches() throws SQLException {
		World world = world();
		PartitionApprovedPlan plan = approve(world);
		world.partition("events", "events_p202611", "2026-11-01", "2026-12-01");
		PartitionParentApplyResult result = apply(world, approved(plan), "events").results().getFirst();
		assertEquals(Status.NOT_APPLIED, result.status());
		assertTrue(result.message().contains("state differs"), result.message());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void refusesAnApprovedPlanWithoutAProvenDatabase() throws SQLException {
		World world = world();
		PartitionApprovedPlan plan = approve(world);
		world.identity = new DatabaseIdentity(null, "16384", "app");
		assertEquals(Status.NOT_APPLIED, apply(world, approved(plan), "events").results().getFirst().status());
		World other = world();
		other.identity = new DatabaseIdentity("7300000000000000002", "16384", "app");
		assertEquals(Status.NOT_APPLIED, apply(other, approved(plan), "events").results().getFirst().status());
		assertTrue(other.executed.isEmpty());
	}

	@Test
	void findsTheChangeAfterAnUnknownCommit() throws SQLException {
		World world = world();
		world.failCommit = true;
		world.commitAppliesAnyway = true;
		PartitionParentApplyResult result = apply(world, options(), "events").results().getFirst();
		assertEquals(Status.VERIFIED_APPLIED, result.status());
		assertTrue(world.events.contains("lock events PT30S"));
	}

	@Test
	void findsTheDatabaseUnchangedAfterAnUnknownCommit() throws SQLException {
		World world = world();
		world.failCommit = true;
		PartitionApplyResult result = apply(world, options(), "events");
		assertEquals(Status.VERIFIED_NOT_APPLIED, result.results().getFirst().status());
		assertFalse(result.isSuccessful());
	}

	@Test
	void keepsTheCommitUncertainWhenItCannotBeChecked() throws SQLException {
		World noReconnect = world();
		noReconnect.failCommit = true;
		assertEquals(Status.COMMIT_UNCERTAIN,
				apply(noReconnect, options(), false, "events").results().getFirst().status());
		World locked = world();
		locked.failCommit = true;
		locked.lockedDuringVerification = true;
		assertEquals(Status.COMMIT_UNCERTAIN, apply(locked, options(), "events").results().getFirst().status());
		World unknown = world();
		unknown.failCommit = true;
		unknown.identity = new DatabaseIdentity(null, null, "app");
		assertEquals(Status.COMMIT_UNCERTAIN, apply(unknown, options(), "events").results().getFirst().status());
	}

	@Test
	void refusesAConnectionInATransactionOfTheCaller() {
		World world = world();
		world.startInTransaction = true;
		assertThrows(IllegalArgumentException.class, () -> apply(world, options(), "events"));
		assertTrue(world.events.isEmpty());
	}

	@Test
	void reportsAFirstReadThatRunsOutOfTime() throws SQLException {
		World world = world().parent("logs", 200);
		world.failFirstLoad = new SQLException("canceling statement due to lock timeout", "55P03");
		PartitionApplyResult result = apply(world, options(), "events", "logs");
		for (PartitionParentApplyResult table : result.results()) {
			assertEquals(Status.FAILED, table.status());
			assertEquals(FailureKind.LOCK_TIMEOUT, table.failureKind());
		}
		assertEquals("finish", world.events.getLast());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void classifiesAnErrorWrappedByTheMetadataReader() throws SQLException {
		World world = world();
		world.failFirstLoad = new RuntimeException(
				new SQLException("canceling statement due to lock timeout", "55P03"));
		PartitionParentApplyResult first = apply(world, options(), "events").results().getFirst();
		assertEquals(FailureKind.LOCK_TIMEOUT, first.failureKind());
		assertEquals("55P03", first.sqlState());
		World again = world();
		again.failSecondLoad = new RuntimeException(
				new IllegalStateException(new SQLException("canceling statement due to statement timeout", "57014")));
		PartitionParentApplyResult underLock = apply(again, options(), "events").results().getFirst();
		assertEquals(Status.FAILED, underLock.status());
		assertEquals(FailureKind.STATEMENT_TIMEOUT, underLock.failureKind());
		assertEquals("57014", underLock.sqlState());
		assertTrue(again.executed.isEmpty());
	}

	@Test
	void givesTheDiscardedConnectionBackBeforeCheckingWithAnother() throws SQLException {
		World world = world();
		world.failCommit = true;
		PartitionApplyResult result = apply(world, options(), "events");
		List<String> events = world.events;
		assertTrue(events.indexOf("abort") < events.indexOf("close main"), events.toString());
		assertTrue(events.indexOf("close main") < events.indexOf("lock events PT30S"), events.toString());
		assertEquals(PartitionApplyResult.ConnectionState.DISCARDED_AND_CLOSED, result.connectionState());
	}

	@Test
	void closesAConnectionWithoutAbortOnlyWhenItIsClosed() throws SQLException {
		World closed = world();
		closed.failCommit = true;
		closed.abortFails = true;
		closed.closedAfterFailedAbort = true;
		PartitionApplyResult result = apply(closed, options(), "events");
		assertEquals(PartitionApplyResult.ConnectionState.DISCARDED_AND_CLOSED, result.connectionState());
		assertTrue(closed.events.contains("close main"));
		World open = world();
		open.failCommit = true;
		open.abortFails = true;
		PartitionApplyResult left = apply(open, options(), "events");
		// the session may still hold the transaction: closing could commit it
		assertFalse(open.events.contains("close main"), open.events.toString());
		assertFalse(open.events.contains("implicit commit"));
		assertEquals(PartitionApplyResult.ConnectionState.DISCARDED, left.connectionState());
		// the session may still hold the transaction, so the state read now does not
		// tell the result
		assertEquals(Status.COMMIT_UNCERTAIN, left.results().getFirst().status());
		assertFalse(open.events.contains("lock events PT30S"));
	}

	@Test
	void discardsTheConnectionOfAnUnknownCommitBeforeCheckingIt() throws SQLException {
		World world = world().parent("logs", 200);
		world.failCommit = true;
		PartitionApplyResult result = apply(world, options(), "events", "logs");
		// the open transaction is ended by abort, never committed by a later
		// setAutoCommit
		assertFalse(world.events.contains("implicit commit"));
		assertTrue(world.events.indexOf("abort") < world.events.indexOf("lock events PT30S"), world.events.toString());
		assertEquals(Status.VERIFIED_NOT_APPLIED, result.results().get(0).status());
		assertEquals(List.of("events_p202612"), world.names("events"));
		// the discarded connection is not used for the next table
		assertEquals(Status.NOT_APPLIED, result.results().get(1).status());
		assertTrue(result.results().get(1).message().contains("discarded"), result.results().get(1).message());
		assertEquals(List.of(), world.names("logs"));
	}

	@Test
	void discardsTheConnectionWhenARollbackFails() throws SQLException {
		World world = world().parent("logs", 200);
		world.failExecuteContaining = "events_p202701";
		world.failExecuteState = "42P17";
		world.failRollback = true;
		PartitionApplyResult result = apply(world, options(), "events", "logs");
		// the rollback that ends the first read fails: nothing is applied on the
		// discarded connection
		assertEquals(Status.NOT_APPLIED, result.results().get(0).status());
		assertTrue(result.results().get(0).message().contains("discarded"), result.results().get(0).message());
		assertEquals(Status.NOT_APPLIED, result.results().get(1).status());
		assertTrue(world.events.contains("abort"));
		assertFalse(world.events.contains("implicit commit"));
		assertEquals(List.of("events_p202612"), world.names("events"));
	}

	@Test
	void comparesTimestampWithTimeZoneBoundsOnTheTimeLineAfterAnUnknownCommit() throws SQLException {
		World world = new World().parent("events", 100);
		world.keyType = DataType.TIMESTAMP_WITH_TIMEZONE;
		world.storeUtc = true;
		world.partition("events", "events_p202612", "2026-11-30 15:00:00+00", "2026-12-31 15:00:00+00");
		world.failCommit = true;
		world.commitAppliesAnyway = true;
		PartitionParentApplyResult result = apply(world, options(), "events").results().getFirst();
		assertEquals(Status.VERIFIED_APPLIED, result.status(), result.message());
	}

	@Test
	void checksTheTableOfAnApprovedPlanWithNothingToCreate() throws SQLException {
		World world = world().partition("events", "events_p202701", "2027-01-01", "2027-02-01");
		PartitionApprovedPlan plan = approve(world);
		assertEquals(Status.NO_CHANGE, apply(world, approved(plan), "events").results().getFirst().status());
		world.parents.put("events", 101L);
		PartitionParentApplyResult replaced = apply(world, approved(plan), "events").results().getFirst();
		assertEquals(Status.NOT_APPLIED, replaced.status());
		assertTrue(replaced.message().contains("not the one of the approved plan"), replaced.message());
	}

	@Test
	void validatesTheTimeouts() {
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionApplyOptions(null, Duration.ZERO, null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionApplyOptions(null, null, Duration.ofSeconds(-1), null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionApplyOptions(null, null, null, Duration.ofDays(2), null));
		// shorter than a millisecond would become 0, which is no limit
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionApplyOptions(null, Duration.ofNanos(1), null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new PartitionApplyOptions(null, null, Duration.ofNanos(999_999), null, null));
		assertEquals(Duration.ofMillis(1),
				new PartitionApplyOptions(null, Duration.ofMillis(1), null, null, null).lockTimeout());
		assertEquals(Duration.ofSeconds(3), PartitionApplyOptions.defaults().lockTimeout());
		assertEquals(Duration.ofSeconds(30), PartitionApplyOptions.defaults().statementTimeout());
	}

	@Test
	void writesApprovedBoundsInAStableForm() {
		assertEquals("2027-01-01,MAXVALUE", PartitionApprovedPlan.canonical(
				List.of(PartitionBoundValue.of("x", LocalDate.of(2027, 1, 1)), PartitionBoundValue.maxValue())));
		assertThrows(IllegalArgumentException.class,
				() -> PartitionApprovedPlan.canonical(List.of(PartitionBoundValue.of("2027-01-01"))));
	}

	// ---- expiry (NORMAL DETACH) ----

	/** Keeps two months before the current one; detaches one partition a run. */
	private static PartitionPolicy expiring(String table) {
		return new PartitionPolicy(table, "public", table, PartitionInterval.MONTH, ZoneId.of("Asia/Tokyo"), 1,
				2, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, null));
	}

	private static PartitionApplyOptions allowDetach() {
		return new PartitionApplyOptions(null, null, null, null, null, Set.of(PartitionExpiry.Action.DETACH), null);
	}

	private static World expiredWorld() {
		World world = world().partition("events", "events_p202608", "2026-08-01", "2026-09-01")
				.partition("events", "events_p202609", "2026-09-01", "2026-10-01")
				.partition("events", "events_p202610", "2026-10-01", "2026-11-01");
		world.oid("events_p202608");
		world.oid("events_p202609");
		return world;
	}

	@Test
	void detachesTheOldestExpiredPartitionAfterTheCreation() throws SQLException {
		World world = expiredWorld();
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(Status.APPLIED, parent.status());
		assertEquals(PartitionExpiryResult.Status.APPLIED, parent.expiry().status());
		assertEquals(List.of("public.events_p202608"), parent.expiry().partitions());
		assertEquals(1, parent.expiry().deferredByLimit());
		assertEquals(List.of("CREATE events events_p202701 2027-01-01 2027-02-01", "DETACH events events_p202608"),
				world.executed);
		assertFalse(world.names("events").contains("events_p202608"));
		assertTrue(world.names("events").contains("events_p202609"));
		assertEquals("events", world.detached.get("events_p202608"));
		// the creation commits first; the expiry starts its own transaction, locks
		// again and records its targets
		List<String> events = world.events;
		int finishedCreate = events.indexOf("tryLock events");
		int clock = events.indexOf("clock");
		int started = events.indexOf("expiry started events [events_p202608#1000]");
		assertTrue(finishedCreate < clock && clock < started, events.toString());
		assertEquals("finished events APPLIED", events.get(events.size() - 2));
		assertTrue(result.isSuccessful());
	}

	@Test
	void detachesWhenNothingIsToBeCreated() throws SQLException {
		World world = expiredWorld().partition("events", "events_p202701", "2027-01-01", "2027-02-01");
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(Status.NO_CHANGE, parent.status());
		assertEquals(PartitionExpiryResult.Status.APPLIED, parent.expiry().status());
		assertEquals(List.of("DETACH events events_p202608"), world.executed);
		assertTrue(result.isSuccessful());
	}

	@Test
	void anExpiryTheApplyDoesNotAllowFails() throws SQLException {
		World world = expiredWorld();
		PartitionApplyResult result = apply(world, options(), true, List.of(expiring("events")));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(Status.APPLIED, parent.status());
		assertEquals(PartitionExpiryResult.Status.NOT_ALLOWED, parent.expiry().status());
		assertEquals(List.of("CREATE events events_p202701 2027-01-01 2027-02-01"), world.executed);
		assertFalse(result.isSuccessful());
	}

	@Test
	void aPolicyWithoutExpiryOnlyReports() throws SQLException {
		World world = expiredWorld();
		PartitionApplyResult result = apply(world, allowDetach(), "events");
		assertEquals(PartitionExpiryResult.Status.NONE, result.results().getFirst().expiry().status());
		assertFalse(world.events.contains("clock"));
		assertTrue(result.isSuccessful());
	}

	@Test
	void doesNotDetachWhenTheClocksDiffer() throws SQLException {
		World world = expiredWorld();
		world.databaseTime = NOW.plus(Duration.ofMinutes(6));
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, expiry.status());
		assertTrue(expiry.message().contains("differs"), expiry.message());
		assertFalse(world.executed.contains("DETACH events events_p202608"));
		assertFalse(result.isSuccessful());
	}

	@Test
	void aSmallClockDifferenceIsAccepted() throws SQLException {
		World world = expiredWorld();
		world.databaseTime = NOW.minus(Duration.ofMinutes(4));
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		assertEquals(PartitionExpiryResult.Status.APPLIED, result.results().getFirst().expiry().status());
	}

	@Test
	void doesNotDetachWithAFixedBaseTime() throws SQLException {
		World world = expiredWorld();
		PartitionApplyOptions options = new PartitionApplyOptions(NOW, null, null, null, null,
				Set.of(PartitionExpiry.Action.DETACH), null);
		PartitionApplyResult result = apply(world, options, true, List.of(expiring("events")));
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, result.results().getFirst().expiry().status());
		assertFalse(world.executed.contains("DETACH events events_p202608"));
	}

	@Test
	void doesNotDetachAfterAFailedCreation() throws SQLException {
		World world = expiredWorld();
		world.failExecuteContaining = "CREATE";
		world.failExecuteState = "42P07";
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(Status.FAILED, parent.status());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, parent.expiry().status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void doesNotDetachWithoutPermission() throws SQLException {
		World world = expiredWorld();
		world.detachPermission = new PermissionCheck(PermissionCheck.Result.DENIED, "no USAGE");
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, expiry.status());
		assertEquals("no USAGE", expiry.message());
		assertFalse(world.events.stream().anyMatch(e -> e.startsWith("expiry started")));
	}

	@Test
	void doesNotDetachATableThatIsNoLongerAPartition() throws SQLException {
		World world = expiredWorld();
		world.stateOverride.put("events_p202608", new PartitionApplySupport.PartitionState(1000L,
				PartitionApplySupport.PartitionState.Kind.DETACH_PENDING));
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, expiry.status());
		assertTrue(expiry.message().contains("DETACH_PENDING"), expiry.message());
	}

	@Test
	void aFailedDetachIsRolledBackAndKeepsTheCreation() throws SQLException {
		World world = expiredWorld();
		world.failExecuteContaining = "DETACH";
		world.failExecuteState = "23503";
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(Status.APPLIED, parent.status());
		assertEquals(PartitionExpiryResult.Status.FAILED, parent.expiry().status());
		assertEquals("23503", parent.expiry().sqlState());
		assertTrue(world.names("events").contains("events_p202701"));
		assertTrue(world.names("events").contains("events_p202608"));
		assertFalse(result.isSuccessful());
	}

	@Test
	void anUnknownDetachCommitIsVerifiedAsApplied() throws SQLException {
		World world = expiredWorld();
		world.failDetachCommit = true;
		world.detachCommitAppliesAnyway = true;
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.VERIFIED_APPLIED, expiry.status());
		assertTrue(result.isSuccessful());
		assertFalse(world.events.contains("implicit commit"));
	}

	@Test
	void anUnknownDetachCommitIsVerifiedAsNotApplied() throws SQLException {
		World world = expiredWorld();
		world.failDetachCommit = true;
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(expiring("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.VERIFIED_NOT_APPLIED, expiry.status());
		assertTrue(world.names("events").contains("events_p202608"));
		assertFalse(result.isSuccessful());
	}

	@Test
	void aReplacedTableAfterAnUnknownCommitNeedsReview() throws SQLException {
		World world = expiredWorld();
		world.failDetachCommit = true;
		world.detachCommitAppliesAnyway = true;
		PartitionApplyResult[] holder = new PartitionApplyResult[1];
		// a table of the same name but another identifier is found by the verification
		world.oids.put("events_p202608", 1000L);
		PartitionApplyResult result = new PartitionApplier(Clock.fixed(NOW, ZoneOffset.UTC)).apply(connection(world),
				() -> {
					world.stateOverride.put("events_p202608", new PartitionApplySupport.PartitionState(5000L,
							PartitionApplySupport.PartitionState.Kind.DETACHED));
					return connection(world, "check");
				}, dialect(world), List.of(expiring("events")), allowDetach(), loader(world), new Recorder(world));
		holder[0] = result;
		assertEquals(PartitionExpiryResult.Status.NEEDS_REVIEW, holder[0].results().getFirst().expiry().status());
	}

	@Test
	void theDetachMustMatchTheApprovedPlan() throws SQLException {
		World world = expiredWorld();
		PartitionApprovedPlan approved = approve(world, expiring("events"), true);
		assertEquals(
				List.of(PartitionApprovedPlan.Operation.CREATE_PARTITION,
						PartitionApprovedPlan.Operation.DETACH_PARTITION),
				approved.parent("events").operations().stream().map(o -> o.operation()).toList());
		PartitionApplyOptions options = new PartitionApplyOptions(null, null, null, null, approved,
				Set.of(PartitionExpiry.Action.DETACH), null);
		PartitionApplyResult result = apply(world, options, true, List.of(expiring("events")));
		assertEquals(PartitionExpiryResult.Status.APPLIED, result.results().getFirst().expiry().status());
		assertEquals("events", world.detached.get("events_p202608"));
	}

	@Test
	void anApprovedPlanWithoutTheDetachStopsTheTable() throws SQLException {
		World world = expiredWorld();
		PartitionApprovedPlan approved = approve(world, expiring("events"), false);
		PartitionApplyOptions options = new PartitionApplyOptions(null, null, null, null, approved,
				Set.of(PartitionExpiry.Action.DETACH), null);
		PartitionApplyResult result = apply(world, options, true, List.of(expiring("events")));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(Status.NOT_APPLIED, parent.status());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, parent.expiry().status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void theReportListsTheDetachesAndTheLimit() throws SQLException {
		World world = expiredWorld();
		PartitionPolicy policy = expiring("events");
		PartitionMaintenanceResult planned = PartitionMaintenance.plan(loader(world).load(null, List.of(policy)),
				List.of(policy), new PartitionPlanOptions(dialect(world),
						new PartitionEnvironment("Fake", "1.0", world.identifierLimit), NOW));
		String json = PartitionPlanReport.toJson(planned);
		assertTrue(json.contains("\"operation\":\"DETACH_PARTITION\"")
				|| json.contains("\"operation\" : \"DETACH_PARTITION\""), json);
		assertTrue(json.contains("DETACH events events_p202608"), json);
		assertTrue(json.contains("deferredByLimit"), json);
		assertTrue(json.contains("\"maxPerRun\""), json);
		String text = PartitionPlanReport.toText(planned);
		assertTrue(text.contains("detach events_p202608"), text);
		assertTrue(text.contains("expired partitions left for later runs: 1"), text);
	}

	// ---- expiry (CONCURRENTLY) ----

	private static PartitionPolicy concurrently(String table) {
		return new PartitionPolicy(table, "public", table, PartitionInterval.MONTH, ZoneId.of("Asia/Tokyo"), 1,
				2, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.CONCURRENTLY, null));
	}

	@Test
	void detachesConcurrentlyOutsideATransactionUnderASessionLock() throws SQLException {
		World world = expiredWorld();
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(concurrently("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.APPLIED, expiry.status(), expiry.message());
		assertEquals(List.of("CREATE events events_p202701 2027-01-01 2027-02-01",
				"DETACH events events_p202608 CONCURRENTLY"), world.executed);
		assertEquals("events", world.detached.get("events_p202608"));
		List<String> events = world.events;
		int lock = events.indexOf("tryLockSession events");
		int started = events.indexOf("expiry started events [events_p202608#1000]");
		int timeouts = events.indexOf("session timeouts PT3S PT30S");
		int unlock = events.indexOf("unlockSession events");
		int restore = events.indexOf("restore {lock_timeout=0, statement_timeout=0}");
		assertTrue(0 <= lock && lock < started && started < timeouts && timeouts < unlock && unlock < restore,
				events.toString());
		assertFalse(events.contains("implicit commit"));
		assertTrue(result.isSuccessful());
		assertEquals(PartitionApplyResult.ConnectionState.OPEN, result.connectionState());
	}

	@Test
	void aPendingDetachStopsNewDetaches() throws SQLException {
		for (PartitionPolicy policy : List.of(expiring("events"), concurrently("events"))) {
			World world = expiredWorld();
			world.pendingDetaches.add("public.events_p202609");
			PartitionApplyResult result = apply(world, allowDetach(), true, List.of(policy));
			PartitionExpiryResult expiry = result.results().getFirst().expiry();
			assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, expiry.status());
			assertTrue(expiry.message().contains("FINALIZE"), expiry.message());
			assertFalse(world.executed.stream().anyMatch(sql -> sql.startsWith("DETACH")), world.executed.toString());
			assertFalse(result.isSuccessful());
		}
	}

	@Test
	void anInterruptedConcurrentDetachIsPending() throws SQLException {
		World world = expiredWorld();
		world.failExecuteContaining = "CONCURRENTLY";
		world.failExecuteState = "57014";
		world.failLeavesPending = true;
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(concurrently("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, expiry.status());
		assertEquals(FailureKind.STATEMENT_TIMEOUT, expiry.failureKind());
		assertTrue(world.events.contains("unlockSession events"));
		assertEquals(PartitionApplyResult.ConnectionState.OPEN, result.connectionState());
		assertFalse(result.isSuccessful());
	}

	@Test
	void aRejectedConcurrentDetachLeavesThePartitionAttached() throws SQLException {
		World world = expiredWorld();
		world.failExecuteContaining = "CONCURRENTLY";
		world.failExecuteState = "23503";
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(concurrently("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.FAILED, expiry.status());
		assertEquals("23503", expiry.sqlState());
		assertTrue(world.names("events").contains("events_p202608"));
	}

	@Test
	void aLostConnectionDuringAConcurrentDetachIsVerified() throws SQLException {
		World world = expiredWorld();
		world.failExecuteContaining = "CONCURRENTLY";
		world.failExecuteState = "08006";
		world.failLeavesPending = true;
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(concurrently("events")));
		PartitionExpiryResult expiry = result.results().getFirst().expiry();
		assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, expiry.status());
		assertTrue(world.events.contains("abort"));
		assertFalse(world.events.contains("unlockSession events"));
		assertFalse(result.isSuccessful());
	}

	@Test
	void anotherRunHoldingTheSessionLockDefers() throws SQLException {
		World world = expiredWorld();
		world.sessionLockedByOther = true;
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(concurrently("events")));
		assertEquals(PartitionExpiryResult.Status.DEFERRED_CONCURRENT, result.results().getFirst().expiry().status());
		assertFalse(world.events.contains("unlockSession events"));
		assertFalse(world.executed.stream().anyMatch(sql -> sql.startsWith("DETACH")));
	}

	@Test
	void settingsThatCannotBePutBackDiscardTheConnection() throws SQLException {
		World world = expiredWorld().parent("orders", 200).partition("orders", "orders_p202612", "2026-12-01",
				"2027-01-01");
		world.restoreFails = true;
		PartitionApplyResult result = apply(world, allowDetach(), true,
				List.of(concurrently("events"), policy("orders")));
		assertEquals(PartitionExpiryResult.Status.APPLIED, result.results().getFirst().expiry().status());
		assertTrue(world.events.contains("abort"));
		assertEquals(Status.NOT_APPLIED, result.results().get(1).status());
		assertFalse(result.isSuccessful());
		assertTrue(result.connectionState() != PartitionApplyResult.ConnectionState.OPEN);
	}

	// ---- recovery (FINALIZE) ----

	private static PartitionPolicy finalizing(String table, int maxPerRun) {
		return new PartitionPolicy(table, "public", table, PartitionInterval.MONTH, ZoneId.of("Asia/Tokyo"), 1,
				2, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.CONCURRENTLY, maxPerRun, true));
	}

	private static PartitionApplyOptions allowFinalize() {
		return new PartitionApplyOptions(null, null, null, null, null,
				Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.FINALIZE), null);
	}

	/**
	 * A world whose oldest partition has a pending detach that an earlier run
	 * recorded.
	 */
	private static World pendingWorld(boolean recorded) throws SQLException {
		World world = expiredWorld();
		world.pendingDetaches.add("public.events_p202608");
		if (recorded) {
			world.records.add(started(world, "CONCURRENTLY", "events_p202608"));
		}
		return world;
	}

	private static PartitionDetachRecords.StartedDetach started(World world, String mode, String name)
			throws SQLException {
		PartitionPolicy policy = finalizing("events", 1);
		PartitionMaintenanceResult planned = PartitionMaintenance.plan(loader(world).load(null, List.of(policy)),
				List.of(policy), new PartitionPlanOptions(dialect(world),
						new PartitionEnvironment("Fake", "1.0", world.identifierLimit), NOW));
		world.loads = 0;
		world.events.clear();
		PlannedPartition expired = planned.results().getFirst().plan().expired().stream()
				.filter(p -> p.name().equals(name)).findFirst().orElseThrow();
		return new PartitionDetachRecords.StartedDetach("runs/r1/events.json", "r1", mode, "PENDING_DETACH", 100,
				new PartitionRunRecorder.DetachTarget("public", name, world.oid(name),
						PartitionApprovedPlan.canonical(expired.bound().lower()),
						PartitionApprovedPlan.canonical(expired.bound().upper())));
	}

	@Test
	void finishesARecordedPendingDetachBeforeAnythingElse() throws SQLException {
		World world = pendingWorld(true);
		PartitionApplyResult result = apply(world, allowFinalize(), true, List.of(finalizing("events", 2)));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.APPLIED, parent.recovery().status(), parent.recovery().message());
		assertEquals(Status.APPLIED, parent.status());
		assertEquals(PartitionExpiryResult.Status.APPLIED, parent.expiry().status(), parent.expiry().message());
		// the finish counts toward maxPerRun 2: one new detach
		assertEquals(List.of("DETACH events events_p202608 FINALIZE",
				"CREATE events events_p202701 2027-01-01 2027-02-01", "DETACH events events_p202609 CONCURRENTLY"),
				world.executed);
		assertTrue(world.events.indexOf("recovery started events events_p202608#1000 1") < world.events
				.indexOf("tryLock events"), world.events.toString());
		assertTrue(world.pendingDetaches.isEmpty());
		assertTrue(result.isSuccessful());
	}

	@Test
	void theFinishCountsTowardTheLimit() throws SQLException {
		World world = pendingWorld(true);
		PartitionApplyResult result = apply(world, allowFinalize(), true, List.of(finalizing("events", 1)));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.APPLIED, parent.recovery().status());
		assertEquals(PartitionExpiryResult.Status.NO_CHANGE, parent.expiry().status());
		assertEquals(1, parent.expiry().deferredByLimit());
		assertFalse(world.executed.contains("DETACH events events_p202609 CONCURRENTLY"));
		assertTrue(result.isSuccessful());
	}

	@Test
	void aPendingDetachWithoutARecordIsLeftAndReported() throws SQLException {
		World world = pendingWorld(false);
		PartitionApplyResult result = apply(world, allowFinalize(), true, List.of(finalizing("events", 2)));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, parent.recovery().status());
		assertTrue(parent.recovery().message().contains("No start record"), parent.recovery().message());
		assertTrue(parent.recovery().message().contains("FINALIZE"), parent.recovery().message());
		// nothing ran: creation goes on, new detaches wait for the pending one
		assertEquals(Status.APPLIED, parent.status());
		assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, parent.expiry().status());
		assertEquals(List.of("CREATE events events_p202701 2027-01-01 2027-02-01"), world.executed);
		assertFalse(result.isSuccessful());
	}

	@Test
	void unreadableRecordsStopTheFinish() throws SQLException {
		World world = pendingWorld(true);
		world.recordProblems.add("runs/r0/events.json: unexpected end of input");
		PartitionApplyResult result = apply(world, allowFinalize(), true, List.of(finalizing("events", 2)));
		PartitionExpiryResult recovery = result.results().getFirst().recovery();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, recovery.status());
		assertTrue(recovery.message().contains("cannot be read"), recovery.message());
		assertFalse(world.executed.stream().anyMatch(sql -> sql.contains("FINALIZE")));
	}

	@Test
	void aRecordThatDoesNotAgreeStopsTheFinish() throws SQLException {
		World world = pendingWorld(false);
		PartitionDetachRecords.StartedDetach other = started(world, "CONCURRENTLY", "events_p202609");
		world.records.add(new PartitionDetachRecords.StartedDetach(other.source(), other.runId(), other.mode(),
				other.status(), other.parentId(), new PartitionRunRecorder.DetachTarget("public", "events_p202608",
						world.oid("events_p202608"), other.target().lower(), other.target().upper())));
		PartitionApplyResult result = apply(world, allowFinalize(), true, List.of(finalizing("events", 2)));
		PartitionExpiryResult recovery = result.results().getFirst().recovery();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, recovery.status());
		assertTrue(recovery.message().contains("does not agree"), recovery.message());
	}

	@Test
	void aRecordOfANormalDetachStopsTheFinish() throws SQLException {
		World world = pendingWorld(false);
		world.records.add(started(world, "NORMAL", "events_p202608"));
		PartitionApplyResult result = apply(world, allowFinalize(), true, List.of(finalizing("events", 2)));
		assertTrue(result.results().getFirst().recovery().message().contains("which runs in a transaction"));
	}

	@Test
	void theApplyMustAllowTheFinish() throws SQLException {
		World world = pendingWorld(true);
		PartitionApplyResult result = apply(world, allowDetach(), true, List.of(finalizing("events", 2)));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.NOT_ALLOWED, parent.recovery().status());
		assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, parent.expiry().status());
		assertFalse(world.executed.stream().anyMatch(sql -> sql.contains("FINALIZE")));
		assertFalse(result.isSuccessful());
	}

	@Test
	void aFailedFinishStopsTheTable() throws SQLException {
		World world = pendingWorld(true);
		world.failExecuteContaining = "FINALIZE";
		world.failExecuteState = "57014";
		PartitionApplyResult result = apply(world, allowFinalize(), true, List.of(finalizing("events", 2)));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, parent.recovery().status());
		assertEquals(Status.NOT_APPLIED, parent.status());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, parent.expiry().status());
		assertTrue(world.executed.isEmpty(), world.executed.toString());
		assertTrue(world.events.contains("unlockSession events"));
		assertFalse(result.isSuccessful());
	}

	@Test
	void anApprovedPlanCoversTheFinishAndWhatFollows() throws SQLException {
		World world = pendingWorld(true);
		PartitionPolicy policy = finalizing("events", 2);
		PartitionApprovedPlan approved = approve(world, policy, true);
		assertEquals(List.of(PartitionApprovedPlan.Operation.FINALIZE_PARTITION,
				PartitionApprovedPlan.Operation.CREATE_PARTITION, PartitionApprovedPlan.Operation.DETACH_PARTITION),
				approved.parent("events").operations().stream().map(o -> o.operation()).toList());
		world.events.clear();
		PartitionApplyOptions options = new PartitionApplyOptions(null, null, null, null, approved,
				Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.FINALIZE), null);
		PartitionApplyResult result = apply(world, options, true, List.of(policy));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.APPLIED, parent.recovery().status(), parent.recovery().message());
		assertEquals(Status.APPLIED, parent.status(), parent.message());
		assertEquals(PartitionExpiryResult.Status.APPLIED, parent.expiry().status(), parent.expiry().message());
		assertTrue(result.isSuccessful());
	}

	@Test
	void anApprovedPlanWithoutTheFinishStopsIt() throws SQLException {
		World world = pendingWorld(true);
		PartitionPolicy policy = finalizing("events", 2);
		World before = pendingWorld(true);
		before.pendingDetaches.clear();
		PartitionApprovedPlan approved = approve(before, policy, true);
		PartitionApplyOptions options = new PartitionApplyOptions(null, null, null, null, approved,
				Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.FINALIZE), null);
		PartitionApplyResult result = apply(world, options, true, List.of(policy));
		PartitionParentApplyResult parent = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, parent.recovery().status());
		assertFalse(world.executed.stream().anyMatch(sql -> sql.contains("FINALIZE")));
		assertFalse(result.isSuccessful());
	}

	@Test
	void aPendingDetachIsReportedWhenThePolicyDoesNotFinishIt() throws SQLException {
		World world = pendingWorld(true);
		PartitionPolicy policy = concurrently("events");
		PartitionMaintenanceResult planned = PartitionMaintenance.plan(loader(world).load(null, List.of(policy)),
				List.of(policy), new PartitionPlanOptions(dialect(world),
						new PartitionEnvironment("Fake", "1.0", world.identifierLimit), NOW));
		PartitionPlan plan = planned.results().getFirst().plan();
		assertTrue(plan.finalizes().isEmpty());
		assertTrue(plan.detaches().isEmpty());
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.DETACH_PENDING));
	}
	// archive and drop of tables detached by earlier runs

	private static final PartitionExpiry.Archive ARCHIVE = new PartitionExpiry.Archive("archive", null);

	private static final PartitionExpiry.Drop DROP_AFTER_3_MONTHS = new PartitionExpiry.Drop(java.time.Period.ofMonths(3),
			null);

	private static PartitionPolicy retiring(PartitionExpiry.Archive archive, PartitionExpiry.Drop drop) {
		return new PartitionPolicy("events", "public", "events", PartitionInterval.MONTH, ZoneId.of("Asia/Tokyo"), 1,
				2, null, new PartitionExpiry(PartitionExpiry.Action.DETACH,
						PartitionExpiry.Mode.NORMAL, null, false, archive, drop));
	}

	private static PartitionApplyOptions allow(PartitionExpiry.Action... actions) {
		return new PartitionApplyOptions(null, null, null, null, null, Set.of(actions), null);
	}

	private static PartitionApplyOptions allowAll() {
		return allow(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.ARCHIVE, PartitionExpiry.Action.DROP);
	}

	/** Nothing to create and nothing expired: only the retirement runs. */
	private static World retireWorld() {
		return world().partition("events", "events_p202701", "2027-01-01", "2027-02-01");
	}

	/** A table an earlier run detached and confirmed, now in {@code schema}. */
	private static void detachedTable(World world, long id, String name, String schema, Instant detachedAt) {
		world.standalone.put(id, new String[] { schema, name });
		world.detachedRecords.add(new PartitionDetachRecords.DetachedTable("runs/old/" + name + ".json", "old-run", 100,
				new PartitionRunRecorder.DetachTarget("public", name, id, "2026-01-01", "2026-02-01"), detachedAt));
	}

	private static PartitionApplyResult retire(World world, PartitionApplyOptions options,
			PartitionExpiry.Archive archive, PartitionExpiry.Drop drop) throws SQLException {
		return apply(world, options, true, List.of(retiring(archive, drop)));
	}

	@Test
	void archivesATableDetachedByAnEarlierRun() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, null);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.APPLIED, table.archive().status(), table.archive().message());
		assertEquals(PartitionExpiryResult.Status.NONE, table.drop().status());
		assertEquals(List.of("ARCHIVE public.events_p202601 archive"), world.executed);
		assertEquals("archive", world.standalone.get(5001L)[0]);
		assertEquals(List.of(new PartitionExpiryResult.Outcome(5001, "public", "events_p202601",
				PartitionExpiryResult.Status.APPLIED, NOW)), table.archive().outcomes());
		// checked by identifier, locked, checked again, then recorded before the DDL
		List<String> events = world.events;
		int lock = events.indexOf("lockTable public.events_p202601");
		assertTrue(lock > 0);
		assertEquals("retire permissions 5001 archive", events.get(lock - 1));
		assertEquals("tablesById [5001]", events.get(lock - 2));
		assertEquals("tablesById [5001]", events.get(lock + 1));
		assertEquals("checkArchive 5001 archive", events.get(lock + 2));
		assertEquals("retire permissions 5001 archive", events.get(lock + 3));
		assertEquals("retire started ARCHIVE public.events_p202601#5001", events.get(lock + 4));
		assertTrue(result.isSuccessful());
	}

	@Test
	void aProblemOfTheDatabaseStopsEveryChange() throws SQLException {
		World world = retireWorld().partition("events", "events_p202610", "2026-10-01", "2026-11-01");
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.applyProblem = "DDL is not transactional";
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(Status.NOT_APPLIED, table.status());
		assertEquals("DDL is not transactional", table.message());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.expiry().status());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.archive().status());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.drop().status());
		assertTrue(world.executed.isEmpty());
		assertFalse(result.isSuccessful());
	}

	@Test
	void doesNotArchiveWithoutThePermissionOfTheApply() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		PartitionApplyResult result = retire(world, allow(PartitionExpiry.Action.DETACH), ARCHIVE,
				DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.NOT_ALLOWED, table.archive().status());
		assertEquals(PartitionExpiryResult.Status.NOT_ALLOWED, table.drop().status());
		assertTrue(world.executed.isEmpty());
		assertFalse(result.isSuccessful());
	}

	@Test
	void dropsOnlyArchivedTablesWhenArchiving() throws SQLException {
		World world = retireWorld();
		// in the archive schema since an earlier run: due for the drop
		detachedTable(world, 5001, "events_p202601", "archive", Instant.parse("2026-02-01T00:00:00Z"));
		// still in the original schema: archived first, never dropped from there
		detachedTable(world, 5002, "events_p202602", "public", Instant.parse("2026-03-01T00:00:00Z"));
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.APPLIED, table.archive().status(), table.archive().message());
		assertEquals(PartitionExpiryResult.Status.APPLIED, table.drop().status(), table.drop().message());
		assertEquals(List.of("ARCHIVE public.events_p202602 archive", "DROPTABLE archive.events_p202601"),
				world.executed);
		assertFalse(world.standalone.containsKey(5001L));
		assertEquals("archive", world.standalone.get(5002L)[0]);
		assertTrue(result.isSuccessful());
	}

	@Test
	void dropsAfterTheDelayFromTheDetach() throws SQLException {
		World world = retireWorld();
		// 2026-09-05 in Tokyo plus three months is after now (2026-12-05 10:00 Tokyo)
		detachedTable(world, 5001, "events_p202608", "public", Instant.parse("2026-09-05T02:00:00Z"));
		detachedTable(world, 5002, "events_p202607", "public", Instant.parse("2026-08-01T00:00:00Z"));
		PartitionApplyResult result = retire(world, allowAll(), null, DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.APPLIED, table.drop().status(), table.drop().message());
		assertEquals(List.of("DROPTABLE public.events_p202607"), world.executed);
		assertTrue(world.standalone.containsKey(5001L));
		assertEquals(0, table.drop().deferredByLimit());
	}

	@Test
	void leavesTablesOverTheLimitForLaterRuns() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		detachedTable(world, 5002, "events_p202602", "public", Instant.parse("2026-03-01T00:00:00Z"));
		detachedTable(world, 5003, "events_p202603", "public", Instant.parse("2026-01-15T00:00:00Z"));
		PartitionApplyResult result = retire(world, allowAll(), new PartitionExpiry.Archive("archive", 2), null);
		PartitionParentApplyResult table = result.results().getFirst();
		// oldest detach first
		assertEquals(List.of("ARCHIVE public.events_p202603 archive", "ARCHIVE public.events_p202601 archive"),
				world.executed);
		assertEquals(1, table.archive().deferredByLimit());
		assertTrue(result.isSuccessful());
	}

	@Test
	void doesNotDropATableWithoutADetachTime() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", null);
		PartitionApplyResult result = retire(world, allowAll(), null, DROP_AFTER_3_MONTHS);
		assertEquals(PartitionExpiryResult.Status.NO_CHANGE, result.results().getFirst().drop().status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void theEarliestConfirmationCounts() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-11-01T00:00:00Z"));
		world.detachedRecords.add(new PartitionDetachRecords.DetachedTable("runs/older/x.json", "older-run", 100,
				new PartitionRunRecorder.DetachTarget("public", "events_p202601", 5001, "2026-01-01", "2026-02-01"),
				Instant.parse("2026-02-01T00:00:00Z")));
		PartitionApplyResult result = retire(world, allowAll(), null, DROP_AFTER_3_MONTHS);
		assertEquals(PartitionExpiryResult.Status.APPLIED, result.results().getFirst().drop().status());
	}

	@Test
	void doesNotTouchATableThatChanged() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.standalone.put(5001L, new String[] { "public", "renamed" });
		detachedTable(world, 5002, "events_p202602", "other", Instant.parse("2026-02-01T00:00:00Z"));
		detachedTable(world, 5003, "events_p202603", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.standalone.put(5003L, new String[] { "public", "events_p202603", "partition" });
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.NO_CHANGE, table.archive().status());
		assertEquals(PartitionExpiryResult.Status.NO_CHANGE, table.drop().status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void plansWarnAboutChangedAndUncertainTables() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.standalone.put(5001L, new String[] { "public", "renamed" });
		detachedTable(world, 5002, "events_p202602", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.retireEvents.add(new PartitionDetachRecords.RetireEvent("r", "old-run", "ARCHIVE", "COMMIT_UNCERTAIN", 5002));
		detachedTable(world, 5003, "events_p202603", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.retireEvents.add(new PartitionDetachRecords.RetireEvent("r", "old-run", "DROP", "APPLIED", 5003));
		// a table of the current run does not count
		detachedTable(world, 5004, "events_p202604", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.detachedRecords.set(world.detachedRecords.size() - 1, new PartitionDetachRecords.DetachedTable("now",
				"this-run", 100, world.detachedRecords.getLast().target(), Instant.parse("2026-02-01T00:00:00Z")));
		PartitionRetirement.Plan plan = PartitionRetirement.plan(connection(world), new FakeSupport(world),
				dialect(world).createPartitionDdlFactory(), retiring(ARCHIVE, null),
				new ParentTableIdentity(100, "public", "events"), IDENTITY, new Recorder(world), NOW, "this-run");
		assertTrue(plan.archives().isEmpty());
		assertEquals(List.of(PartitionPlanIssue.Code.RETIRE_NEEDS_REVIEW, PartitionPlanIssue.Code.RETIRE_NEEDS_REVIEW,
				PartitionPlanIssue.Code.RETIRE_NEEDS_REVIEW), plan.issues().stream().map(PartitionPlanIssue::code).toList());
		assertFalse(plan.hasErrors());
	}

	@Test
	void unreadableRecordsStopTheArchiveAndTheDrop() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.historyProblems.add("runs/x/y.json: broken");
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.archive().status());
		assertTrue(table.archive().message().contains("broken"), table.archive().message());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.drop().status());
		assertTrue(world.executed.isEmpty());
		assertFalse(result.isSuccessful());
	}

	@Test
	void aNameCollisionStopsTheArchiveAndTheDrop() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		detachedTable(world, 5002, "events_p202512", "archive", Instant.parse("2026-01-01T00:00:00Z"));
		world.archiveConflicts.add("relation events_p202601_pkey");
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.archive().status());
		assertTrue(table.archive().message().contains("events_p202601_pkey"), table.archive().message());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.drop().status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void aMissingArchiveSchemaStopsTheArchive() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.archiveSchemaExists = false;
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, null);
		PartitionExpiryResult archive = result.results().getFirst().archive();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, archive.status());
		assertTrue(archive.message().contains("does not exist"), archive.message());
	}

	@Test
	void aTableChangedWhileItWasLockedIsNotTouched() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.onLockTable = () -> world.standalone.put(5001L, new String[] { "public", "events_p202601", "partition" });
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, null);
		PartitionExpiryResult archive = result.results().getFirst().archive();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, archive.status());
		assertTrue(world.executed.isEmpty());
		assertFalse(world.events.stream().anyMatch(e -> e.startsWith("retire started")));
	}

	@Test
	void aLockTimeoutOnTheTableFails() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.failLockTable = true;
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.FAILED, table.archive().status());
		assertEquals(FailureKind.LOCK_TIMEOUT, table.archive().failureKind());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.drop().status());
		assertEquals(PartitionApplyResult.ConnectionState.OPEN, result.connectionState());
	}

	@Test
	void permissionsAreCheckedBeforeTheDdl() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.retirePermission = new PermissionCheck(PermissionCheck.Result.DENIED, "not the owner");
		PartitionApplyResult result = retire(world, allowAll(), null, DROP_AFTER_3_MONTHS);
		PartitionExpiryResult drop = result.results().getFirst().drop();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, drop.status());
		assertTrue(drop.message().contains("not the owner"));
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void verifiesAnArchiveWithAnUnknownCommitResult() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		detachedTable(world, 5002, "events_p202512", "archive", Instant.parse("2026-01-01T00:00:00Z"));
		world.failCommit = true;
		world.commitAppliesAnyway = true;
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, DROP_AFTER_3_MONTHS);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.VERIFIED_APPLIED, table.archive().status(), table.archive().message());
		assertEquals(1, table.archive().outcomes().size());
		assertEquals(PartitionApplyResult.ConnectionState.DISCARDED_AND_CLOSED, result.connectionState());
		// the verification takes the run lock with the verification wait
		assertTrue(world.events.contains("lock events PT30S"));
		// the drop does not run on a discarded connection
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.drop().status());
	}

	@Test
	void anArchiveVerifiedAfterALostCommitFailsWhileTablesAreLeft() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		detachedTable(world, 5002, "events_p202602", "public", Instant.parse("2026-03-01T00:00:00Z"));
		world.failCommit = true;
		world.commitAppliesAnyway = true;
		PartitionApplyResult result = retire(world, allowAll(), new PartitionExpiry.Archive("archive", 2), null);
		PartitionExpiryResult archive = result.results().getFirst().archive();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, archive.status(), archive.message());
		assertTrue(archive.message().contains("public.events_p202602"), archive.message());
		assertEquals(List.of(new PartitionExpiryResult.Outcome(5001, "public", "events_p202601",
				PartitionExpiryResult.Status.VERIFIED_APPLIED, NOW)), archive.outcomes());
		assertEquals(List.of("ARCHIVE public.events_p202601 archive"), world.executed);
		assertEquals("public", world.standalone.get(5002L)[0]);
		assertFalse(archive.isSuccessful());
		assertFalse(result.isSuccessful());
	}

	@Test
	void aDropVerifiedAfterALostCommitFailsWhileTablesAreLeft() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		detachedTable(world, 5002, "events_p202602", "public", Instant.parse("2026-03-01T00:00:00Z"));
		world.failCommit = true;
		world.commitAppliesAnyway = true;
		PartitionApplyResult result = retire(world, allowAll(), null,
				new PartitionExpiry.Drop(java.time.Period.ofMonths(3), 2));
		PartitionExpiryResult drop = result.results().getFirst().drop();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, drop.status(), drop.message());
		assertEquals(1, drop.outcomes().size());
		assertEquals(PartitionExpiryResult.Status.VERIFIED_APPLIED, drop.outcomes().getFirst().status());
		assertEquals(1, world.executed.size());
		assertTrue(world.standalone.containsKey(5002L));
		assertFalse(result.isSuccessful());
	}

	@Test
	void aSuccessThatLeavesTablesIsNotASuccess() {
		PartitionExpiryResult verified = new PartitionExpiryResult(PartitionExpiryResult.Status.VERIFIED_APPLIED,
				null, null, "found detached", List.of(), List.of("public.a", "public.b"), 0);
		assertEquals(verified, PartitionApplier.leftAfter(verified, List.of()));
		PartitionExpiryResult left = PartitionApplier.leftAfter(verified, List.of("public.b"));
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, left.status());
		assertTrue(left.message().contains("public.b"), left.message());
		PartitionExpiryResult failed = PartitionExpiryResult.of(PartitionExpiryResult.Status.FAILED, "x");
		assertEquals(failed, PartitionApplier.leftAfter(failed, List.of("public.b")));
	}

	@Test
	void verifiesAnArchiveThatWasNotCommitted() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.failCommit = true;
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, null);
		PartitionExpiryResult archive = result.results().getFirst().archive();
		assertEquals(PartitionExpiryResult.Status.VERIFIED_NOT_APPLIED, archive.status());
		assertTrue(archive.outcomes().isEmpty());
		assertFalse(result.isSuccessful());
	}

	@Test
	void verifiesADropWithAnUnknownCommitResult() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.failCommit = true;
		world.commitAppliesAnyway = true;
		PartitionApplyResult result = retire(world, allowAll(), null, DROP_AFTER_3_MONTHS);
		assertEquals(PartitionExpiryResult.Status.VERIFIED_APPLIED, result.results().getFirst().drop().status());
	}

	@Test
	void anUnknownDropStaysUncertainWithoutAWayToCheck() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.failCommit = true;
		world.commitAppliesAnyway = true;
		PartitionApplyResult result = apply(world, allowAll(), false, List.of(retiring(null, DROP_AFTER_3_MONTHS)));
		assertEquals(PartitionExpiryResult.Status.COMMIT_UNCERTAIN, result.results().getFirst().drop().status());
	}

	@Test
	void aFixedBaseTimeDoesNotRetire() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		PartitionApplyResult result = retire(world,
				new PartitionApplyOptions(NOW, null, null, null, null,
						Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.ARCHIVE), null),
				ARCHIVE, null);
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, result.results().getFirst().archive().status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void aClockSkewDoesNotRetire() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.databaseTime = NOW.plus(Duration.ofHours(1));
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, null);
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, result.results().getFirst().archive().status());
		assertTrue(world.executed.isEmpty());
	}

	@Test
	void aFailedExpiryStopsTheRetirement() throws SQLException {
		World world = expiredWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		world.failExecuteContaining = "DETACH";
		world.failExecuteState = "23503";
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, null);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.FAILED, table.expiry().status());
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, table.archive().status());
		assertFalse(world.executed.stream().anyMatch(e -> e.startsWith("ARCHIVE")));
	}

	@Test
	void aTableDetachedInTheRunIsNotArchivedInIt() throws SQLException {
		World world = expiredWorld();
		PartitionApplyResult result = retire(world, allowAll(), ARCHIVE, null);
		PartitionParentApplyResult table = result.results().getFirst();
		assertEquals(PartitionExpiryResult.Status.APPLIED, table.expiry().status());
		assertEquals(List.of(new PartitionExpiryResult.Outcome(world.oid("events_p202608"), "public", "events_p202608",
				PartitionExpiryResult.Status.APPLIED, NOW)), table.expiry().outcomes());
		assertEquals(PartitionExpiryResult.Status.NO_CHANGE, table.archive().status());
		assertFalse(world.executed.stream().anyMatch(e -> e.startsWith("ARCHIVE")));
	}

	@Test
	void anApprovedPlanMustListTheSameTables() throws SQLException {
		World world = retireWorld();
		detachedTable(world, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		PartitionPolicy policy = retiring(ARCHIVE, null);
		PartitionPolicyResult planned = PartitionMaintenance.plan(loader(world).load(connection(world), List.of(policy)),
				List.of(policy), new PartitionPlanOptions(dialect(world),
						new PartitionEnvironment("Fake", "1.0", world.identifierLimit), NOW))
				.results().getFirst();
		ParentTableIdentity parent = new ParentTableIdentity(100, "public", "events");
		PartitionRetirement.Plan retirement = PartitionRetirement.plan(connection(world), new FakeSupport(world),
				dialect(world).createPartitionDdlFactory(), policy, parent, IDENTITY, new Recorder(world), NOW, null);
		List<PartitionApprovedPlan.ApprovedOperation> operations = new ArrayList<>(
				PartitionApprovedPlan.operations(planned.plan()));
		operations.addAll(PartitionApprovedPlan.retirements(retirement));
		PartitionApprovedPlan approved = new PartitionApprovedPlan(IDENTITY, List.of(new ApprovedParent("events",
				planned.policyFingerprint(), planned.stateFingerprint(), parent, operations)));
		PartitionApplyResult result = apply(world,
				new PartitionApplyOptions(null, null, null, null, approved, allowAll().allowedExpiryOperations(), null),
				true, List.of(policy));
		assertEquals(PartitionExpiryResult.Status.APPLIED, result.results().getFirst().archive().status(),
				result.results().getFirst().archive().message());

		World other = retireWorld();
		detachedTable(other, 5001, "events_p202601", "public", Instant.parse("2026-02-01T00:00:00Z"));
		detachedTable(other, 5002, "events_p202602", "public", Instant.parse("2026-01-01T00:00:00Z"));
		PartitionApplyResult rejected = apply(other,
				new PartitionApplyOptions(null, null, null, null, approved, allowAll().allowedExpiryOperations(), null),
				true, List.of(policy));
		PartitionExpiryResult archive = rejected.results().getFirst().archive();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, archive.status());
		assertTrue(archive.message().contains("approved plan"), archive.message());
		assertTrue(other.executed.isEmpty());
	}
}
