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
						return EnumSet.of(PartitionOperation.CREATE_RANGE);
					}

					@Override
					public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
						return List.of(new SqlOperation("CREATE " + parent.getName() + " " + partition.getName() + " "
								+ bound.lower().get(0).value() + " " + bound.upper().get(0).value(),
								SqlType.ADD_PARTITION));
					}

					@Override
					public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
						throw new UnsupportedOperationException();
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
								result.add(new ExistingPartition("public", table.getName(),
										PartitionBound.range(
												List.of(PartitionBoundValue.of(table.getPartitionParent().getLowValue())),
												List.of(PartitionBoundValue.of(table.getPartitionParent().getHighValue())),
												table.getPartitionParent().getLowValue())));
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
						if (world.failCommit) {
							if (world.commitAppliesAnyway) {
								applyPending(world);
							}
							throw new SQLException("connection lost during commit", "08006");
						}
						applyPending(world);
						return null;
					case "createStatement":
						return statement(world);
					default:
						throw new UnsupportedOperationException(method.getName());
					}
				});
	}

	private static void applyPending(World world) {
		for (String[] p : world.pending) {
			world.committed.get(p[0]).add(new String[] { p[1], stored(world, p[2]), stored(world, p[3]) });
		}
		world.pending.clear();
	}

	/** Bounds of date-times with offsets are read back in UTC, as with a UTC session. */
	private static String stored(World world, String value) {
		if (!world.storeUtc) {
			return value;
		}
		return java.time.OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC)
				.format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")) + "+00";
	}

	private static Statement statement(World world) {
		return (Statement) Proxy.newProxyInstance(PartitionApplierTest.class.getClassLoader(),
				new Class<?>[] { Statement.class }, (proxy, method, args) -> {
					switch (method.getName()) {
					case "execute":
						String sql = (String) args[0];
						if (world.failExecuteContaining != null && sql.contains(world.failExecuteContaining)) {
							throw new SQLException("rejected", world.failExecuteState);
						}
						world.executed.add(sql);
						String[] parts = sql.split(" ");
						world.pending.add(new String[] { parts[1], parts[2], parts[3], parts[4] });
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

	static final class Recorder implements PartitionRunRecorder {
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
		public void finish(PartitionApplyResult result) throws IOException {
			event("finish");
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
	void classifiesStatementTimeoutsAndDdlErrors() throws SQLException {
		World world = world();
		world.failExecuteContaining = "events_p202701";
		world.failExecuteState = "57014";
		assertEquals(FailureKind.STATEMENT_TIMEOUT, apply(world, options(), "events").results().getFirst().failureKind());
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
		PartitionPolicy policy = policy("events");
		Catalog catalog;
		try {
			catalog = loader(world).load(null, List.of(policy));
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
		world.loads = 0;
		PartitionPolicyResult planned = PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(dialect(world), new PartitionEnvironment("Fake", "1.0", world.identifierLimit),
						NOW))
				.results().getFirst();
		return new PartitionApprovedPlan(world.identity,
				List.of(new ApprovedParent("events", planned.policyFingerprint(), planned.stateFingerprint(),
						new ParentTableIdentity(world.parents.get("events"), "public", "events"),
						PartitionApprovedPlan.creates(planned.plan()))));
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
		world.failFirstLoad = new RuntimeException(new SQLException("canceling statement due to lock timeout", "55P03"));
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
		// the open transaction is ended by abort, never committed by a later setAutoCommit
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
		assertEquals(Status.FAILED, result.results().get(0).status());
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
		assertEquals(Duration.ofMillis(1), new PartitionApplyOptions(null, Duration.ofMillis(1), null, null, null)
				.lockTimeout());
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
}
