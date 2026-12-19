package com.sqlapp.data.db.partition;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionApplySupport.PermissionCheck;
import com.sqlapp.data.db.partition.PartitionApprovedPlan.ApprovedOperation;
import com.sqlapp.data.db.partition.PartitionApprovedPlan.ApprovedParent;
import com.sqlapp.data.db.partition.PartitionParentApplyResult.Status;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Applies partition maintenance: it creates the missing partitions of the
 * current and the coming periods. Expired partitions are only reported.
 * <p>
 * For each table, in its own transaction: set the timeouts, take the run lock
 * without waiting, read the table again and plan again, check that the table
 * is the same, check an approved plan, the preconditions and the permissions,
 * record the start, run the DDL in order and commit. A table that fails is
 * rolled back and the next tables go on; the run is then not successful. The
 * DDL is never run again automatically.
 * </p>
 * <p>
 * When the commit result is not known, a new connection takes the run lock,
 * waiting a limited time, and reads the table: the result is
 * {@link Status#VERIFIED_APPLIED}, {@link Status#VERIFIED_NOT_APPLIED},
 * {@link Status#NEEDS_REVIEW}, or stays {@link Status#COMMIT_UNCERTAIN} when the
 * database cannot be shown to be the same or cannot be read.
 * </p>
 * <p>
 * The connection must be in auto commit: the apply runs its own transactions
 * and never joins one of the caller. A connection whose transaction state is no
 * longer known, after an unknown commit result or a failed rollback, is
 * discarded with {@link Connection#abort} at once: it is not used again and its
 * settings are not put back, so that nothing on it can be committed later.
 * </p>
 */
public class PartitionApplier {

	/** Opens a new connection to the same database. */
	@FunctionalInterface
	public interface ConnectionProvider {
		Connection open() throws SQLException;
	}

	private final Clock clock;

	private final PartitionValueParser parser;

	public PartitionApplier() {
		this(Clock.systemUTC());
	}

	public PartitionApplier(Clock clock) {
		this.clock = Objects.requireNonNull(clock, "clock");
		this.parser = StrictPartitionValueParser.getInstance();
	}

	/**
	 * @param connection connection to apply with; its auto commit setting is put
	 *                   back afterwards
	 * @param reconnect  opens a new connection to check an unknown commit result,
	 *                   or {@code null}
	 * @param dialect    dialect of the database
	 * @param policies   policies
	 * @param options    options
	 * @param loader     reads the tables of the policies
	 * @param recorder   keeps the record of the run
	 * @return the result of each policy
	 * @throws PartitionApplyException when the run cannot be recorded; nothing is
	 *                                 applied after that point
	 * @throws SQLException            when the database cannot be read before any
	 *                                 table is applied
	 */
	public PartitionApplyResult apply(Connection connection, ConnectionProvider reconnect, Dialect dialect,
			List<PartitionPolicy> policies, PartitionApplyOptions options, PartitionCatalogLoader loader,
			PartitionRunRecorder recorder) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(dialect, "dialect");
		Objects.requireNonNull(policies, "policies");
		Objects.requireNonNull(loader, "loader");
		Objects.requireNonNull(recorder, "recorder");
		if (!connection.getAutoCommit()) {
			throw new IllegalArgumentException(
					"The connection must be in auto commit: an apply runs its own transactions and does not join one");
		}
		PartitionApplyOptions resolved = options == null ? PartitionApplyOptions.defaults() : options;
		Instant startedAt = clock.instant();
		Instant baseTime = resolved.baseTime() != null ? resolved.baseTime() : startedAt;
		PartitionApplySupport support = dialect.createPartitionApplySupport();
		PartitionInspector inspector = dialect.createPartitionInspector();
		DatabaseIdentity identity = support == null ? DatabaseIdentity.UNKNOWN : support.identify(connection);
		PartitionRunInfo run = new PartitionRunInfo(UUID.randomUUID().toString(), startedAt, baseTime, identity);
		try {
			recorder.start(run);
		} catch (IOException e) {
			throw new PartitionApplyException("The run cannot be recorded; nothing was applied", e);
		}
		Context context = new Context(connection, reconnect, dialect, support, inspector, resolved, loader, recorder,
				run);
		context.records = recorder instanceof PartitionDetachRecords records ? records : null;
		List<PartitionParentApplyResult> results = new ArrayList<>();
		try {
			connection.setAutoCommit(false);
			PartitionMaintenanceResult initial;
			String databaseProblem = null;
			try {
				if (support != null) {
					support.setTimeouts(connection, resolved.lockTimeout(), resolved.statementTimeout());
					databaseProblem = support.applyProblem(connection);
				}
				context.environment = inspector == null ? PartitionEnvironment.UNKNOWN : inspector.observe(connection);
				initial = PartitionMaintenance.plan(loader.load(connection, policies), policies,
						planOptions(context, connection));
				endTransaction(context);
			} catch (SQLException | RuntimeException e) {
				endTransaction(context);
				SQLException sqlException = findSqlException(e);
				FailureKind kind = sqlException != null && support != null ? support.classify(sqlException)
						: FailureKind.OTHER;
				String sqlState = sqlException != null ? sqlException.getSQLState() : null;
				for (PartitionPolicy policy : policies) {
					results.add(new PartitionParentApplyResult(policy.id(), policy.schemaName(), policy.tableName(), null,
							Status.FAILED, kind, sqlState, "The tables could not be read: " + e.getMessage(), List.of(),
							null, false));
				}
				return finish(recorder, run, results, context);
			}
			String stopReason = null;
			String blockedReason = databaseProblem != null ? databaseProblem
					: approvalProblem(resolved.approvedPlan(), identity);
			for (int i = 0; i < policies.size(); i++) {
				PartitionPolicy policy = policies.get(i);
				PartitionPolicyResult planned = initial.results().get(i);
				PartitionParentApplyResult result;
				if (stopReason != null) {
					result = result(policy, planned, null, Status.NOT_APPLIED, null, null, stopReason, List.of());
				} else if (support == null || inspector == null) {
					result = result(policy, planned, null, Status.NOT_APPLIED, null, null,
							"Applying partition maintenance is not supported for this database", List.of());
				} else if (blockedReason != null) {
					result = result(policy, planned, null, Status.NOT_APPLIED, null, null, blockedReason, List.of());
				} else {
					PartitionExpiryResult recovery = PartitionExpiryResult.NONE;
					if (planned.plan() != null && !planned.plan().finalizes().isEmpty()) {
						recovery = recover(context, policy, planned);
					}
					PartitionPolicyResult replanned = planned;
					String replanProblem = null;
					if (recovery.status() == PartitionExpiryResult.Status.APPLIED
							|| recovery.status() == PartitionExpiryResult.Status.VERIFIED_APPLIED) {
						context.recovered.merge(policy.id(), 1, Integer::sum);
						try {
							replanned = replanInTransaction(context, policy);
						} catch (SQLException | RuntimeException e) {
							replanProblem = "The table could not be planned again after the pending detach was finished: "
									+ e.getMessage();
						}
					}
					if (stopsTheTable(recovery)) {
						result = result(policy, planned, null, Status.NOT_APPLIED, null, null,
								"The finish of the pending detach is " + recovery.status()
										+ "; nothing else is done for the table",
								List.of());
					} else if (context.stopReason != null) {
						result = result(policy, planned, null, Status.NOT_APPLIED, null, null, context.stopReason,
								List.of());
					} else if (replanProblem != null) {
						result = result(policy, planned, null, Status.FAILED, null, null, replanProblem, List.of());
					} else if (!hasCreates(replanned)) {
						result = unchangedBeforeLock(context, policy, replanned);
					} else {
						result = applyParent(context, policy, replanned);
					}
					result = result.withRecovery(recovery);
				}
				if (context.stopReason != null && stopReason == null) {
					stopReason = context.stopReason;
				}
				if (policy.expiry() != null) {
					PartitionExpiryResult expiry;
					if (stopReason != null) {
						expiry = PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, stopReason);
					} else if (support == null || inspector == null || blockedReason != null) {
						expiry = PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
								blockedReason != null ? blockedReason
										: "Applying partition maintenance is not supported for this database");
					} else {
						expiry = expire(context, policy, result);
					}
					result = result.withExpiry(expiry);
					if (context.stopReason != null && stopReason == null) {
						stopReason = context.stopReason;
					}
				}
				if (policy.expiry() != null && policy.expiry().retires()) {
					String blocked = stopReason != null ? stopReason
							: support == null || inspector == null
									? "Applying partition maintenance is not supported for this database"
									: blockedReason;
					result = retire(context, policy, result, blocked);
					if (context.stopReason != null && stopReason == null) {
						stopReason = context.stopReason;
					}
				}
				try {
					recorder.parentFinished(run, result);
				} catch (IOException e) {
					result = result.withRecordFailed();
					if (stopReason == null) {
						stopReason = "The result of " + policy.id() + " could not be recorded; the run was stopped";
					}
				}
				results.add(result);
			}
		} finally {
			if (!context.discarded && support != null) {
				try {
					support.runEnded(connection);
				} catch (SQLException | RuntimeException e) {
					discard(context, "the session settings could not be put back: " + e.getMessage());
				}
			}
			if (!context.discarded) {
				try {
					connection.setAutoCommit(true);
				} catch (SQLException e) {
					// the connection is broken; nothing is left open on it
				}
			}
		}
		return finish(recorder, run, results, context);
	}

	private static PartitionApplyResult finish(PartitionRunRecorder recorder, PartitionRunInfo run,
			List<PartitionParentApplyResult> results, Context context) {
		PartitionApplyResult.ConnectionState state = !context.discarded ? PartitionApplyResult.ConnectionState.OPEN
				: context.released ? PartitionApplyResult.ConnectionState.DISCARDED_AND_CLOSED
						: PartitionApplyResult.ConnectionState.DISCARDED;
		PartitionApplyResult result = new PartitionApplyResult(run, results, false, state);
		try {
			recorder.finish(result);
		} catch (IOException e) {
			result = new PartitionApplyResult(run, results, true, state);
		}
		return result;
	}

	private static final class Context {
		final Connection connection;
		final ConnectionProvider reconnect;
		final Dialect dialect;
		final PartitionApplySupport support;
		final PartitionInspector inspector;
		final PartitionApplyOptions options;
		final PartitionCatalogLoader loader;
		final PartitionRunRecorder recorder;
		final PartitionRunInfo run;
		PartitionEnvironment environment;
		String stopReason;
		boolean discarded;
		boolean released;
		boolean clockChecked;
		String clockProblem;
		PartitionDetachRecords records;
		/** Pending detaches finished in this run, by policy. */
		final Map<String, Integer> recovered = new java.util.HashMap<>();

		Context(Connection connection, ConnectionProvider reconnect, Dialect dialect, PartitionApplySupport support,
				PartitionInspector inspector, PartitionApplyOptions options, PartitionCatalogLoader loader,
				PartitionRunRecorder recorder, PartitionRunInfo run) {
			this.connection = connection;
			this.reconnect = reconnect;
			this.dialect = dialect;
			this.support = support;
			this.inspector = inspector;
			this.options = options;
			this.loader = loader;
			this.recorder = recorder;
			this.run = run;
		}
	}

	private static String approvalProblem(PartitionApprovedPlan approved, DatabaseIdentity identity) {
		if (approved == null) {
			return null;
		}
		if (!approved.identity().isComplete()) {
			return "The approved plan does not identify its database; plan again";
		}
		if (!identity.isComplete()) {
			return "The database cannot be identified, so an approved plan cannot be used";
		}
		if (!identity.isSameAs(approved.identity())) {
			return "The approved plan is for another database";
		}
		return null;
	}

	/**
	 * A table with nothing to create. With an approved plan, the table is resolved
	 * so that a replaced table is not taken for the approved one.
	 */
	private PartitionParentApplyResult unchangedBeforeLock(Context context, PartitionPolicy policy,
			PartitionPolicyResult planned) {
		if (context.options.approvedPlan() == null || !isUnchanged(planned)) {
			return unchanged(context, policy, planned, null);
		}
		ParentTableIdentity parent;
		try {
			context.support.setTimeouts(context.connection, context.options.lockTimeout(),
					context.options.statementTimeout());
			parent = context.support.resolveParent(context.connection, planned.schemaName(), planned.tableName());
		} catch (SQLException e) {
			endTransaction(context);
			return result(policy, planned, null, Status.FAILED, context.support.classify(e), e.getSQLState(),
					e.getMessage(), List.of());
		}
		endTransaction(context);
		return unchanged(context, policy, planned, parent);
	}

	/** The plan has partitions to create. */
	private static boolean hasCreates(PartitionPolicyResult planned) {
		return planned.status() == PartitionPolicyResult.Status.CHANGES && !planned.plan().creates().isEmpty();
	}

	/** The plan has nothing to create and no problem; it may have partitions to detach. */
	private static boolean isUnchanged(PartitionPolicyResult planned) {
		return planned.status() == PartitionPolicyResult.Status.NO_CHANGE
				|| planned.status() == PartitionPolicyResult.Status.CHANGES && planned.plan().creates().isEmpty();
	}

	private PartitionParentApplyResult unchanged(Context context, PartitionPolicy policy,
			PartitionPolicyResult planned, ParentTableIdentity parent) {
		if (isUnchanged(planned)) {
			String mismatch = approvalMismatch(context, policy, planned, parent);
			if (mismatch != null) {
				return result(policy, planned, parent, Status.NOT_APPLIED, null, null, mismatch, List.of());
			}
			return result(policy, planned, parent, Status.NO_CHANGE, null, null, null, List.of());
		}
		return result(policy, planned, parent, Status.NOT_APPLIED, null, null,
				"The plan is " + planned.status() + "; see its issues", List.of());
	}

	private PartitionParentApplyResult applyParent(Context context, PartitionPolicy policy,
			PartitionPolicyResult planned) {
		Connection connection = context.connection;
		PartitionApplySupport support = context.support;
		List<String> executed = new ArrayList<>();
		List<String> created = new ArrayList<>();
		Map<String, Long> movedRows = new LinkedHashMap<>();
		PartitionPolicyResult current = planned;
		ParentTableIdentity parent = null;
		PartitionDdlFactory ddlFactory = context.dialect.createPartitionDdlFactory();
		// DDL that commits on its own: each partition stays once it is created
		boolean transactional = ddlFactory == null || ddlFactory.isCreateTransactional();
		try {
			support.setTimeouts(connection, context.options.lockTimeout(), context.options.statementTimeout());
			parent = support.resolveParent(connection, planned.schemaName(), planned.tableName());
			if (parent == null) {
				return rollback(context, result(policy, planned, null, Status.NOT_APPLIED, null, null,
						"The table is not found", executed));
			}
			if (!support.tryLock(connection, parent)) {
				return rollback(context, result(policy, planned, parent, Status.DEFERRED_CONCURRENT, null, null,
						"Another run holds the lock of the table", executed));
			}
			current = replan(context, connection, policy);
			ParentTableIdentity again = support.resolveParent(connection, planned.schemaName(), planned.tableName());
			if (again == null || again.id() != parent.id()) {
				return rollback(context, result(policy, current, parent, Status.NOT_APPLIED, null, null,
						"The table was replaced while the lock was taken", executed));
			}
			if (!hasCreates(current)) {
				return rollback(context, unchanged(context, policy, current, parent));
			}
			String mismatch = approvalMismatch(context, policy, current, parent);
			if (mismatch != null) {
				return rollback(context,
						result(policy, current, parent, Status.NOT_APPLIED, null, null, mismatch, executed));
			}
			for (PlannedPartition create : current.plan().creates()) {
				if (!create.isReady()) {
					String condition = create.sql().isEmpty() ? "there is no SQL"
							: create.preconditions().stream().filter(p -> !p.allowsApply())
									.map(PartitionPrecondition::description).findFirst().orElse("not ready");
					return rollback(context, result(policy, current, parent, Status.NOT_APPLIED, null, null,
							"The operation for " + create.name() + " is not ready: " + condition, executed));
				}
			}
			if (!context.options.allowDefaultRowMove()
					&& current.plan().creates().stream().anyMatch(c -> c.defaultRowMove() != null)) {
				return rollback(context, result(policy, current, parent, Status.NOT_ALLOWED, null, null,
						"The plan moves rows out of the default partition, which the apply does not allow "
								+ "(allowDefaultRowMove); nothing is created for the table",
						executed));
			}
			Set<String> schemas = new LinkedHashSet<>();
			current.plan().creates().forEach(c -> schemas.add(c.schemaName()));
			for (String schema : schemas) {
				PermissionCheck permission = support.checkPermissions(connection, parent, schema);
				if (permission == null || permission.result() != PermissionCheck.Result.GRANTED) {
					String reason = permission == null || permission.message() == null ? "Permissions are not granted"
							: permission.message();
					return rollback(context,
							result(policy, current, parent, Status.NOT_APPLIED, null, null, reason, executed));
				}
			}
			try {
				context.recorder.parentStarted(context.run, current, parent);
			} catch (IOException e) {
				context.stopReason = "The start of " + policy.id() + " could not be recorded; the run was stopped";
				return rollback(context, result(policy, current, parent, Status.NOT_APPLIED, null, null,
						context.stopReason, executed));
			}
			for (PlannedPartition create : current.plan().creates()) {
				if (create.defaultRowMove() != null && create.defaultRowMove().sql() != null) {
					String problem = moveDefaultRows(context, current, create, executed, movedRows);
					if (problem != null) {
						return rollback(context,
								result(policy, current, parent, Status.FAILED, FailureKind.OTHER, null, problem, executed));
					}
					continue;
				}
				int queryTimeout = context.support.queryTimeoutSeconds(context.options.statementTimeout());
				for (SqlOperation operation : create.sql()) {
					try (Statement statement = connection.createStatement()) {
						if (queryTimeout > 0) {
							statement.setQueryTimeout(queryTimeout);
						}
						statement.execute(operation.getSqlText());
					}
					executed.add(operation.getSqlText());
				}
				created.add(create.name());
			}
		} catch (SQLException e) {
			if (!transactional && parent != null && (!executed.isEmpty() || isBroken(context, e))) {
				return afterNonTransactionalError(context, policy, current, parent, executed, created, e);
			}
			endTransaction(context);
			return result(policy, current, parent, Status.FAILED, support.classify(e), e.getSQLState(),
					e.getMessage(), executed);
		} catch (RuntimeException e) {
			endTransaction(context);
			SQLException sqlException = findSqlException(e);
			if (sqlException != null) {
				return result(policy, current, parent, Status.FAILED, support.classify(sqlException),
						sqlException.getSQLState(), sqlException.getMessage(), executed);
			}
			return result(policy, current, parent, Status.FAILED, FailureKind.OTHER, null, e.toString(), executed);
		}
		try {
			connection.commit();
			transactionEnded(context);
		} catch (SQLException e) {
			// The transaction may still be open on the server: a later setAutoCommit or
			// commit on this connection could commit it. End the session first.
			discard(context, "the commit result of " + policy.id() + " is not known");
			return verify(context, policy, current, parent, executed, e);
		}
		return result(policy, current, parent, Status.APPLIED, null, null, null, executed).withMovedRows(movedRows);
	}

	/**
	 * @return {@code true} when the error left the connection unusable, so the
	 *         result of the statement is not known
	 */
	private static boolean isBroken(Context context, SQLException e) {
		return context.support.classify(e) == FailureKind.CONNECTION || isClosed(context.connection);
	}

	/**
	 * The result after an error on a database whose DDL commits on its own: the
	 * partitions created before the error stay. When the connection broke, the
	 * result of the last statement is not known and is read back through a new
	 * connection.
	 */
	private PartitionParentApplyResult afterNonTransactionalError(Context context, PartitionPolicy policy,
			PartitionPolicyResult current, ParentTableIdentity parent, List<String> executed, List<String> created,
			SQLException e) {
		if (isBroken(context, e)) {
			discard(context, "the result of a statement of " + policy.id() + " is not known");
			return verify(context, policy, current, parent, executed, e);
		}
		endTransaction(context);
		return result(policy, current, parent, Status.FAILED, context.support.classify(e), e.getSQLState(),
				e.getMessage() + "; the database commits each statement on its own, so the partitions created before"
						+ " the error stay: " + String.join(", ", created),
				executed);
	}

	/**
	 * Creates a partition and moves the rows of its range out of the default
	 * partition: locks the default partition against writes, checks it again,
	 * counts the rows again and runs the rest of the SQL. See
	 * {@code docs/development/partition-default-rows.md}.
	 *
	 * @return why the table is stopped, or {@code null} when the SQL ran
	 */
	private static String moveDefaultRows(Context context, PartitionPolicyResult current, PlannedPartition create,
			List<String> executed, Map<String, Long> movedRows) throws SQLException {
		Connection connection = context.connection;
		DefaultRowMove move = create.defaultRowMove();
		DefaultRowMove.Sql sql = move.sql();
		execute(connection, sql.lock(), executed);
		DefaultPartitionRows.Reader reader = DefaultPartitionRows.reader(connection, context.support,
				context.dialect.createPartitionDdlFactory());
		if (reader == null) {
			return "The database cannot move rows out of the default partition";
		}
		Table parentTable = new Table(current.tableName());
		parentTable.setSchemaName(current.schemaName());
		ExistingPartition defaultPartition = new ExistingPartition(move.schemaName(), move.name(),
				PartitionBound.defaultBound("DEFAULT"));
		DefaultPartitionRows.Facts facts = reader.facts(parentTable, defaultPartition);
		if (facts.id() != move.id()) {
			return "The default partition " + move.qualifiedName() + " was replaced after it was planned";
		}
		List<String> problems = facts.problems();
		if (!problems.isEmpty()) {
			return problems.getFirst() + "; nothing is created for the table";
		}
		if (!facts.columns().equals(move.columns())) {
			return "The columns of the table changed after it was planned: " + facts.columns();
		}
		long rows = reader.count(parentTable, defaultPartition, current.plan().key(), List.of(create.bound()),
				move.maxRows() + 1).getFirst();
		if (rows > move.maxRows()) {
			return "The default partition " + move.qualifiedName() + " has more than " + move.maxRows()
					+ " rows of the range of " + create.name() + " (defaultPartition.maxRows); nothing is created for the table";
		}
		execute(connection, sql.create(), executed);
		execute(connection, sql.addCheck(), executed);
		long moved;
		try (Statement statement = connection.createStatement()) {
			moved = statement.executeLargeUpdate(sql.move().getSqlText());
		}
		executed.add(sql.move().getSqlText());
		if (moved != rows) {
			return "The move of rows out of the default partition " + move.qualifiedName() + " moved " + moved
					+ " rows where " + rows + " were counted under the lock; nothing is created for the table";
		}
		execute(connection, sql.attach(), executed);
		execute(connection, sql.dropCheck(), executed);
		movedRows.put(PartitionMaintenance.qualified(create.schemaName(), create.name()), moved);
		return null;
	}

	private static void execute(Connection connection, SqlOperation operation, List<String> executed)
			throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute(operation.getSqlText());
		}
		executed.add(operation.getSqlText());
	}

	private PartitionPolicyResult replan(Context context, Connection connection, PartitionPolicy policy)
			throws SQLException {
		Catalog catalog = context.loader.load(connection, List.of(policy));
		return PartitionMaintenance.plan(catalog, List.of(policy), planOptions(context, connection)).results()
				.getFirst();
	}

	/**
	 * @return options of a plan on the connection, with a reader of default
	 *         partitions where the dialect can move rows out of them
	 */
	private static PartitionPlanOptions planOptions(Context context, Connection connection) {
		return new PartitionPlanOptions(context.dialect, context.environment, context.run.baseTime(),
				DefaultPartitionRows.reader(connection, context.support, context.dialect.createPartitionDdlFactory()),
				PartitionKey.resolver(connection, context.support));
	}

	private static String approvalMismatch(Context context, PartitionPolicy policy, PartitionPolicyResult current,
			ParentTableIdentity parent) {
		PartitionApprovedPlan approved = context.options.approvedPlan();
		if (approved == null) {
			return null;
		}
		ApprovedParent approvedParent = approved.parent(policy.id());
		if (approvedParent == null) {
			return "The approved plan has no policy " + policy.id();
		}
		if (approvedParent.parent() == null) {
			return "The approved plan does not identify the table of " + policy.id();
		}
		if (parent == null) {
			return "The table of " + policy.id() + " is not found, so it cannot be checked against the approved plan";
		}
		if (!parent.equals(approvedParent.parent())) {
			return "The table is not the one of the approved plan: " + parent + " / " + approvedParent.parent();
		}
		if (!Objects.equals(approvedParent.policyFingerprint(), current.policyFingerprint())) {
			return "The policy differs from the approved plan";
		}
		if (context.recovered.getOrDefault(policy.id(), 0) > 0) {
			// this run finished a pending detach of the approved plan, which changed the state: only the
			// creation is compared, and nothing may be left to finish
			if (current.plan() == null || !current.plan().finalizes().isEmpty()) {
				return "A pending detach is left after finishing the one of the approved plan; plan again";
			}
			List<ApprovedOperation> approvedCreates = approvedParent.operations().stream()
					.filter(o -> o.operation().isCreate()).toList();
			if (!PartitionApprovedPlan.creates(current.plan()).equals(approvedCreates)) {
				return "The partitions to create differ from the approved plan; plan again";
			}
			return null;
		}
		if (!Objects.equals(approvedParent.stateFingerprint(), current.stateFingerprint())) {
			return "The database state differs from the approved plan; plan again";
		}
		List<ApprovedOperation> operations = current.plan() == null ? List.of()
				: PartitionApprovedPlan.operations(current.plan());
		if (!operations.equals(approvedParent.partitionOperations())) {
			return "The operations differ from the approved plan; plan again";
		}
		return null;
	}

	/** A recovery that ran its DDL and did not succeed stops the table. */
	private static boolean stopsTheTable(PartitionExpiryResult recovery) {
		return switch (recovery.status()) {
		case FAILED, COMMIT_UNCERTAIN, NEEDS_REVIEW, PENDING_DETACH, VERIFIED_NOT_APPLIED -> true;
		default -> false;
		};
	}

	private PartitionPolicyResult replanInTransaction(Context context, PartitionPolicy policy) throws SQLException {
		try {
			context.support.setTimeouts(context.connection, context.options.lockTimeout(),
					context.options.statementTimeout());
			return replan(context, context.connection, policy);
		} finally {
			endTransaction(context);
		}
	}

	/** What to do by hand when a pending detach is not finished automatically. */
	private static final String FINALIZE_BY_HAND = " Check the partition and finish the detach by hand with "
			+ "ALTER TABLE ... DETACH PARTITION ... FINALIZE, or fix the records and run again.";

	/**
	 * Finishes a pending concurrent detach before anything else of the table, when
	 * the policy asks for it, the apply allows {@link PartitionExpiry.Action#FINALIZE},
	 * and a start record of sqlapp matches the database, the table, the partition
	 * and its bound. Everything is checked again under the session lock before the
	 * DDL; a missing, unreadable or different record stops it.
	 */
	private PartitionExpiryResult recover(Context context, PartitionPolicy policy, PartitionPolicyResult planned) {
		if (!context.options.allowedExpiryOperations().contains(PartitionExpiry.Action.FINALIZE)) {
			return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_ALLOWED,
					"The policy finishes pending detaches, which the apply does not allow (FINALIZE)."
							+ FINALIZE_BY_HAND);
		}
		if (context.options.baseTime() != null) {
			return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
					"An apply with a fixed base time does not finish pending detaches." + FINALIZE_BY_HAND);
		}
		if (context.records == null) {
			return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
					"There are no run records to check the pending detach against." + FINALIZE_BY_HAND);
		}
		if (!context.run.identity().isComplete()) {
			return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
					"The database is not fully identified, so the run records cannot be matched." + FINALIZE_BY_HAND);
		}
		ConcurrentSession session = new ConcurrentSession();
		try {
			return recover(context, policy, planned, session);
		} finally {
			releaseSession(context, session);
		}
	}

	private PartitionExpiryResult recover(Context context, PartitionPolicy policy, PartitionPolicyResult planned,
			ConcurrentSession session) {
		Connection connection = context.connection;
		PartitionApplySupport support = context.support;
		List<String> names = new ArrayList<>();
		PartitionRunRecorder.DetachTarget target;
		ParentTableIdentity parent;
		PlannedPartition finalize;
		try {
			support.setTimeouts(connection, context.options.lockTimeout(), context.options.statementTimeout());
			parent = support.resolveParent(connection, planned.schemaName(), planned.tableName());
			if (parent == null) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, "The table is not found");
			}
			if (!support.tryLockSession(connection, parent)) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.DEFERRED_CONCURRENT,
						"Another run holds the lock of the table");
			}
			session.lockedParent = parent;
			PartitionPolicyResult current = replan(context, connection, policy);
			ParentTableIdentity again = support.resolveParent(connection, planned.schemaName(), planned.tableName());
			if (again == null || again.id() != parent.id()) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
						"The table was replaced while the lock was taken");
			}
			if (current.plan() == null || current.status() != PartitionPolicyResult.Status.CHANGES) {
				endTransaction(context);
				return PartitionExpiryResult.of(
						current.status() == PartitionPolicyResult.Status.NO_CHANGE
								? PartitionExpiryResult.Status.NO_CHANGE
								: PartitionExpiryResult.Status.NOT_APPLIED,
						"The plan made under the lock is " + current.status());
			}
			String mismatch = recoveryApprovalMismatch(context, policy, current, parent);
			if (mismatch != null) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, mismatch);
			}
			List<PlannedPartition> finalizes = current.plan().finalizes();
			if (finalizes.isEmpty()) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NO_CHANGE,
						"No detach is pending any more");
			}
			if (finalizes.size() != 1) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
						"More than one detach is pending: " + finalizes.stream().map(PlannedPartition::name).toList()
								+ "." + FINALIZE_BY_HAND);
			}
			finalize = finalizes.getFirst();
			String qualified = PartitionMaintenance.qualified(finalize.schemaName(), finalize.name());
			names.add(qualified);
			if (finalize.sql().isEmpty()) {
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						"The database cannot finish the detach of " + finalize.name() + "." + FINALIZE_BY_HAND,
						List.of(), names, 0);
			}
			List<String> pending = support.pendingDetaches(connection, parent);
			if (!pending.equals(List.of(qualified))) {
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						"The pending detaches of the table are " + pending + ", not " + qualified + "."
								+ FINALIZE_BY_HAND,
						List.of(), names, 0);
			}
			PartitionApplySupport.PartitionState state = support.partitionState(connection, parent,
					finalize.schemaName(), finalize.name());
			if (state.kind() != PartitionApplySupport.PartitionState.Kind.DETACH_PENDING || state.id() == null) {
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						"The table " + finalize.name() + " is " + state.kind() + ", not pending detach",
						List.of(), names, 0);
			}
			PermissionCheck permission = support.checkDetachPermissions(connection, parent, finalize.schemaName());
			if (permission == null || permission.result() != PermissionCheck.Result.GRANTED) {
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						permission == null || permission.message() == null ? "Permissions are not granted"
								: permission.message(),
						List.of(), names, 0);
			}
			target = new PartitionRunRecorder.DetachTarget(finalize.schemaName(), finalize.name(), state.id(),
					PartitionApprovedPlan.canonical(finalize.bound().lower()),
					PartitionApprovedPlan.canonical(finalize.bound().upper()));
			List<PartitionDetachRecords.StartedDetach> matched = new ArrayList<>();
			String recordProblem = matchRecords(context, parent, target, matched);
			if (recordProblem != null) {
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						recordProblem + FINALIZE_BY_HAND, List.of(), names, 0);
			}
			try {
				context.recorder.recoveryStarted(context.run, current, parent, target, matched);
			} catch (IOException e) {
				context.stopReason = "The start of the finish of a pending detach of " + policy.id()
						+ " could not be recorded; the run was stopped";
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						context.stopReason, List.of(), names, 0);
			}
			endTransaction(context);
			if (context.discarded) {
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						context.stopReason, List.of(), names, 0);
			}
		} catch (SQLException | RuntimeException e) {
			endTransaction(context);
			SQLException sqlException = findSqlException(e);
			return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED,
					sqlException != null ? support.classify(sqlException) : FailureKind.OTHER,
					sqlException != null ? sqlException.getSQLState() : null,
					"The pending detach could not be checked: "
							+ (sqlException != null ? sqlException.getMessage() : e.toString()),
					List.of(), names, 0);
		}
		return detachConcurrently(context, session, parent, List.of(finalize), List.of(target), names, 0);
	}

	/**
	 * Finds the start records of the partition, by its identifier, in the records
	 * of the database and the table. Every record found must be of a concurrent
	 * detach and agree with the partition; no record may be unreadable.
	 *
	 * @return why the detach is not finished, or {@code null}
	 */
	private static String matchRecords(Context context, ParentTableIdentity parent,
			PartitionRunRecorder.DetachTarget target, List<PartitionDetachRecords.StartedDetach> matched) {
		PartitionDetachRecords.Lookup lookup;
		try {
			lookup = context.records.find(context.run.identity(), parent);
		} catch (IOException | RuntimeException e) {
			return "The run records cannot be read: " + e.getMessage() + ".";
		}
		if (!lookup.problems().isEmpty()) {
			return "Some run records cannot be read, so the pending detach is not finished automatically: "
					+ lookup.problems() + ".";
		}
		for (PartitionDetachRecords.StartedDetach started : lookup.detaches()) {
			if (started.parentId() == parent.id() && started.target().id() == target.id()) {
				matched.add(started);
			}
		}
		if (matched.isEmpty()) {
			return "No start record of sqlapp is found for " + target.name() + " (identifier " + target.id()
					+ "); it may have been started by another program or with other records.";
		}
		for (PartitionDetachRecords.StartedDetach started : matched) {
			PartitionRunRecorder.DetachTarget recorded = started.target();
			if (!ranOutsideTransaction(context, started.mode())) {
				return "The start record " + started.source() + " is of a " + started.mode()
						+ " detach, which runs in a transaction, not of one that can be left pending.";
			}
			if (!Objects.equals(recorded.schemaName(), target.schemaName())
					|| !Objects.equals(recorded.name(), target.name())
					|| !Objects.equals(recorded.lower(), target.lower())
					|| !Objects.equals(recorded.upper(), target.upper())) {
				return "The start record " + started.source() + " does not agree with the partition: recorded "
						+ recorded + ", found " + target + ".";
			}
		}
		return null;
	}

	private static boolean ranOutsideTransaction(Context context, String mode) {
		if (PartitionExpiry.Mode.CONCURRENTLY.name().equals(mode)) {
			return true;
		}
		try {
			return mode != null && outsideTransaction(context,
					PartitionExpiry.Mode.valueOf(mode) == PartitionExpiry.Mode.CONCURRENTLY
							? PartitionDdlFactory.DetachMode.CONCURRENTLY
							: PartitionDdlFactory.DetachMode.NORMAL);
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	/**
	 * Compares the finish of a pending detach with an approved plan: the plan made
	 * under the lock must be the approved one in full, before anything changes.
	 */
	private static String recoveryApprovalMismatch(Context context, PartitionPolicy policy,
			PartitionPolicyResult current, ParentTableIdentity parent) {
		PartitionApprovedPlan approved = context.options.approvedPlan();
		if (approved == null) {
			return null;
		}
		ApprovedParent approvedParent = approved.parent(policy.id());
		if (approvedParent == null) {
			return "The approved plan has no policy " + policy.id();
		}
		if (approvedParent.parent() == null || !approvedParent.parent().equals(parent)) {
			return "The table is not the one of the approved plan";
		}
		if (!Objects.equals(approvedParent.policyFingerprint(), current.policyFingerprint())) {
			return "The policy differs from the approved plan";
		}
		if (!Objects.equals(approvedParent.stateFingerprint(), current.stateFingerprint())) {
			return "The database state differs from the approved plan; plan again";
		}
		if (!PartitionApprovedPlan.operations(current.plan()).equals(approvedParent.partitionOperations())) {
			return "The operations differ from the approved plan; plan again";
		}
		return null;
	}

	/**
	 * Runs the expiry operations of a table after its creation, in their own
	 * transaction: both the policy and the apply must allow them, the creation
	 * must have succeeded, and the clocks of the database and the apply must
	 * agree.
	 */
	private PartitionExpiryResult expire(Context context, PartitionPolicy policy,
			PartitionParentApplyResult created) {
		PartitionExpiry expiry = policy.expiry();
		if (!PartitionApplyResult.DEFAULT_SUCCESS.contains(created.status())) {
			return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
					"Expired partitions are not detached because the creation is " + created.status());
		}
		if (!context.options.allowedExpiryOperations().contains(expiry.action())) {
			return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_ALLOWED,
					"The policy has the expiry operation " + expiry.action() + ", which the apply does not allow");
		}
		if (context.options.baseTime() != null) {
			return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
					"An apply with a fixed base time does not run expiry operations");
		}
		String clockProblem = clockProblem(context);
		if (clockProblem != null) {
			return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, clockProblem);
		}
		if (expiry.mode() != PartitionExpiry.Mode.CONCURRENTLY && !outsideTransaction(context, expiry.detachMode())) {
			return expire(context, policy, created, null);
		}
		ConcurrentSession session = new ConcurrentSession();
		try {
			return expire(context, policy, created, session);
		} finally {
			releaseSession(context, session);
		}
	}

	/**
	 * @return {@code true} when the detach of the mode runs outside a transaction,
	 *         one statement at a time, as a concurrent detach does
	 */
	private static boolean outsideTransaction(Context context, PartitionDdlFactory.DetachMode mode) {
		PartitionDdlFactory factory = context.dialect.createPartitionDdlFactory();
		return factory != null && factory.requiresNoTransaction(mode);
	}

	/**
	 * The run lock, the timeouts and the auto commit of a concurrent detach,
	 * which runs outside a transaction.
	 */
	private static final class ConcurrentSession {
		ParentTableIdentity lockedParent;
		Map<String, String> savedSettings;
		boolean autoCommit;
	}

	/**
	 * Puts the connection back as the run uses it: the session lock released, the
	 * session settings back and auto commit off. When that cannot be shown, the
	 * connection is discarded.
	 */
	private static void releaseSession(Context context, ConcurrentSession session) {
		if (context.discarded) {
			return;
		}
		Connection connection = context.connection;
		try {
			boolean back = true;
			if (session.lockedParent != null) {
				back &= context.support.unlockSession(connection, session.lockedParent);
			}
			if (session.savedSettings != null) {
				back &= context.support.restoreSessionSettings(connection, session.savedSettings);
			}
			if (!back) {
				discard(context, "the session lock or settings of a concurrent detach could not be put back");
				return;
			}
			if (session.autoCommit) {
				connection.setAutoCommit(false);
			} else {
				endTransaction(context);
			}
		} catch (SQLException | RuntimeException e) {
			discard(context, "the session lock or settings of a concurrent detach could not be put back: "
					+ e.getMessage());
		}
	}

	/**
	 * Detaches in a transaction, or, with {@code session}, checks in a
	 * transaction under a session lock and detaches concurrently outside it.
	 */
	private PartitionExpiryResult expire(Context context, PartitionPolicy policy, PartitionParentApplyResult created,
			ConcurrentSession session) {
		Connection connection = context.connection;
		PartitionApplySupport support = context.support;
		List<String> executed = new ArrayList<>();
		List<String> names = new ArrayList<>();
		int deferred = 0;
		ParentTableIdentity parent = null;
		List<PartitionRunRecorder.DetachTarget> targets = new ArrayList<>();
		try {
			support.setTimeouts(connection, context.options.lockTimeout(), context.options.statementTimeout());
			parent = support.resolveParent(connection, created.schemaName(), created.tableName());
			if (parent == null) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, "The table is not found");
			}
			boolean locked;
			if (session == null) {
				locked = support.tryLock(connection, parent);
			} else {
				locked = support.tryLockSession(connection, parent);
				if (locked) {
					session.lockedParent = parent;
				}
			}
			if (!locked) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.DEFERRED_CONCURRENT,
						"Another run holds the lock of the table");
			}
			PartitionPolicyResult current = replan(context, connection, policy);
			ParentTableIdentity again = support.resolveParent(connection, created.schemaName(), created.tableName());
			if (again == null || again.id() != parent.id()) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
						"The table was replaced while the lock was taken");
			}
			if (!isUnchanged(current) && !hasCreates(current)) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
						"The plan made under the lock is " + current.status() + "; see its issues");
			}
			List<PlannedPartition> detaches = current.plan().detaches();
			deferred = current.plan().expiryDeferred();
			int recovered = context.recovered.getOrDefault(policy.id(), 0);
			if (recovered > 0) {
				// the finish of a pending detach counts toward maxPerRun, as it did in the plan made before it
				int allowed = Math.max(0, policy.expiry().maxPerRun() - recovered);
				if (detaches.size() > allowed) {
					deferred += detaches.size() - allowed;
					detaches = detaches.subList(0, allowed);
				}
			}
			String mismatch = expiryApprovalMismatch(context, policy, current, parent,
					created.status() == Status.NO_CHANGE && recovered == 0, detaches);
			if (mismatch != null) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, mismatch);
			}
			List<String> pending = support.pendingDetaches(connection, parent);
			if (!pending.isEmpty()) {
				endTransaction(context);
				return PartitionExpiryResult.of(PartitionExpiryResult.Status.PENDING_DETACH,
						"A detach of " + pending + " is pending; finish it with DETACH PARTITION ... FINALIZE before new partitions are detached");
			}
			if (detaches.isEmpty()) {
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NO_CHANGE, null, null, null, List.of(),
						List.of(), deferred);
			}
			Set<String> schemas = new LinkedHashSet<>();
			for (PlannedPartition detach : detaches) {
				names.add(PartitionMaintenance.qualified(detach.schemaName(), detach.name()));
				schemas.add(detach.schemaName());
				if (!detach.isReady()) {
					endTransaction(context);
					return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
							"The detach of " + detach.name() + " is not ready", List.of(), names, deferred);
				}
			}
			for (String schema : schemas) {
				PermissionCheck permission = support.checkDetachPermissions(connection, parent, schema);
				if (permission == null || permission.result() != PermissionCheck.Result.GRANTED) {
					endTransaction(context);
					return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
							permission == null || permission.message() == null ? "Permissions are not granted"
									: permission.message(),
							List.of(), names, deferred);
				}
			}
			for (PlannedPartition detach : detaches) {
				PartitionApplySupport.PartitionState state = support.partitionState(connection, parent,
						detach.schemaName(), detach.name());
				if (state.kind() != PartitionApplySupport.PartitionState.Kind.ATTACHED) {
					endTransaction(context);
					return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
							"The table " + detach.name() + " is not a partition of the table: " + state.kind(),
							List.of(), names, deferred);
				}
				targets.add(new PartitionRunRecorder.DetachTarget(detach.schemaName(), detach.name(), state.id(),
						PartitionApprovedPlan.canonical(detach.bound().lower()),
						PartitionApprovedPlan.canonical(detach.bound().upper())));
			}
			try {
				context.recorder.expiryStarted(context.run, current, parent, targets);
			} catch (IOException e) {
				context.stopReason = "The start of the expiry operations of " + policy.id()
						+ " could not be recorded; the run was stopped";
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						context.stopReason, List.of(), names, deferred);
			}
			if (session != null) {
				endTransaction(context);
				if (context.discarded) {
					return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
							context.stopReason, List.of(), names, deferred);
				}
				return detachConcurrently(context, session, parent, detaches, targets, names, deferred);
			}
			for (PlannedPartition detach : detaches) {
				for (SqlOperation operation : detach.sql()) {
					try (Statement statement = connection.createStatement()) {
						statement.execute(operation.getSqlText());
					}
					executed.add(operation.getSqlText());
				}
			}
			// A transactional detach that creates a new staging table (e.g. SQL Server SWITCH)
			// assigns the table id during the DDL; refresh any unset target id before recording.
			for (int i = 0; i < targets.size(); i++) {
				PartitionRunRecorder.DetachTarget target = targets.get(i);
				if (target.id() == 0L) {
					PartitionApplySupport.PartitionState after = support.partitionState(connection, parent,
							target.schemaName(), target.name());
					if (after.id() != null && after.id() != 0L) {
						targets.set(i, new PartitionRunRecorder.DetachTarget(target.schemaName(), target.name(),
								after.id(), target.lower(), target.upper()));
					}
				}
			}
		} catch (SQLException | RuntimeException e) {
			endTransaction(context);
			SQLException sqlException = findSqlException(e);
			return new PartitionExpiryResult(PartitionExpiryResult.Status.FAILED,
					sqlException != null ? support.classify(sqlException) : FailureKind.OTHER,
					sqlException != null ? sqlException.getSQLState() : null,
					sqlException != null ? sqlException.getMessage() : e.toString(), executed, names, deferred);
		}
		try {
			connection.commit();
			transactionEnded(context);
		} catch (SQLException e) {
			discard(context, "the commit result of the expiry operations of " + policy.id() + " is not known");
			return verifyExpiry(context, parent, targets, executed, names, deferred, e);
		}
		return new PartitionExpiryResult(PartitionExpiryResult.Status.APPLIED, null, null, null, executed, names,
				deferred).withOutcomes(outcomes(targets, PartitionExpiryResult.Status.APPLIED));
	}

	/**
	 * @return the targets as confirmed now, by the clock of the apply
	 */
	private List<PartitionExpiryResult.Outcome> outcomes(List<PartitionRunRecorder.DetachTarget> targets,
			PartitionExpiryResult.Status status) {
		Instant now = clock.instant();
		return targets.stream()
				.map(t -> new PartitionExpiryResult.Outcome(t.id(), t.schemaName(), t.name(), status, now)).toList();
	}

	/**
	 * Runs {@code DETACH PARTITION ... CONCURRENTLY} outside a transaction, one
	 * partition at a time, and reads the state of each partition after it. A
	 * detach that ends with an error may have finished its first transaction:
	 * the partition is then pending, and no further partition is started.
	 */
	private PartitionExpiryResult detachConcurrently(Context context, ConcurrentSession session,
			ParentTableIdentity parent, List<PlannedPartition> detaches, List<PartitionRunRecorder.DetachTarget> targets,
			List<String> names, int deferred) {
		Connection connection = context.connection;
		PartitionApplySupport support = context.support;
		List<String> executed = new ArrayList<>();
		List<PartitionExpiryResult.Outcome> confirmed = new ArrayList<>();
		try {
			connection.setAutoCommit(true);
			session.autoCommit = true;
			session.savedSettings = support.setSessionTimeouts(connection, context.options.lockTimeout(),
					context.options.statementTimeout());
		} catch (SQLException | RuntimeException e) {
			SQLException sqlException = findSqlException(e);
			return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED,
					sqlException != null ? support.classify(sqlException) : FailureKind.OTHER,
					sqlException != null ? sqlException.getSQLState() : null,
					"The session could not be prepared for a concurrent detach: " + e.getMessage(), executed, names,
					deferred);
		}
		for (int i = 0; i < detaches.size(); i++) {
			PlannedPartition detach = detaches.get(i);
			PartitionRunRecorder.DetachTarget target = targets.get(i);
			try {
				support.executeDetach(connection, parent, detach, executed);
			} catch (SQLException | RuntimeException e) {
				SQLException sqlException = findSqlException(e);
				FailureKind kind = sqlException != null ? support.classify(sqlException) : FailureKind.OTHER;
				PartitionExpiryResult failed = new PartitionExpiryResult(PartitionExpiryResult.Status.FAILED, kind,
						sqlException != null ? sqlException.getSQLState() : null,
						"The detach of " + target.name() + " outside a transaction failed: "
								+ (sqlException != null ? sqlException.getMessage() : e.toString()),
						executed, names, deferred);
				PartitionExpiryResult after = afterConcurrentError(context, parent, target, failed, sqlException);
				List<String> left = detaches.subList(i + 1, detaches.size()).stream()
						.map(p -> PartitionMaintenance.qualified(p.schemaName(), p.name())).toList();
				return leftAfter(after, left).withOutcomes(confirmed).withOutcomes(
						after.status() == PartitionExpiryResult.Status.VERIFIED_APPLIED
								? outcomes(List.of(target), PartitionExpiryResult.Status.VERIFIED_APPLIED)
								: List.of());
			}
			try {
				PartitionApplySupport.PartitionState state = support.partitionState(connection, parent,
						target.schemaName(), target.name());
				if (target.id() == 0L && state.id() != null && state.id() != 0L
						&& state.kind() == PartitionApplySupport.PartitionState.Kind.DETACHED) {
					target = new PartitionRunRecorder.DetachTarget(target.schemaName(), target.name(), state.id(),
							target.lower(), target.upper());
					targets.set(i, target);
				}
				if (state.id() == null || state.id() != target.id()
						|| state.kind() != PartitionApplySupport.PartitionState.Kind.DETACHED) {
					return new PartitionExpiryResult(PartitionExpiryResult.Status.NEEDS_REVIEW, null, null,
							"The concurrent detach of " + target.name() + " ended, but the table is " + state.kind(),
							executed, names, deferred).withOutcomes(confirmed);
				}
				confirmed.addAll(outcomes(List.of(target), PartitionExpiryResult.Status.APPLIED));
			} catch (SQLException | RuntimeException e) {
				discard(context, "the state after a concurrent detach could not be read");
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NEEDS_REVIEW, null, null,
						"The concurrent detach of " + target.name() + " ended, but its result could not be read: "
								+ e.getMessage(),
						executed, names, deferred).withOutcomes(confirmed);
			}
		}
		return new PartitionExpiryResult(PartitionExpiryResult.Status.APPLIED, null, null, null, executed, names,
				deferred).withOutcomes(confirmed);
	}

	/**
	 * Reads the state of a partition after its concurrent detach failed: through
	 * the same connection when it still works, otherwise through a new one.
	 */
	private PartitionExpiryResult afterConcurrentError(Context context, ParentTableIdentity parent,
			PartitionRunRecorder.DetachTarget target, PartitionExpiryResult failed, SQLException error) {
		if (failed.failureKind() != FailureKind.CONNECTION) {
			try {
				PartitionApplySupport.PartitionState state = context.support.partitionState(context.connection,
						parent, target.schemaName(), target.name());
				if (state.id() != null && state.id() == target.id()) {
					switch (state.kind()) {
					case ATTACHED:
						return failed;
					case DETACH_PENDING:
						return withStatus(failed, PartitionExpiryResult.Status.PENDING_DETACH,
								"The detach is pending and needs FINALIZE");
					case DETACHED:
						return withStatus(failed, PartitionExpiryResult.Status.VERIFIED_APPLIED,
								"The partition was found detached");
					default:
						break;
					}
				}
				return withStatus(failed, PartitionExpiryResult.Status.NEEDS_REVIEW,
						"The table " + target.name() + " is " + state.kind());
			} catch (SQLException | RuntimeException e) {
				// read it through a new connection
			}
		}
		discard(context, "the connection failed during the concurrent detach of " + target.name());
		SQLException cause = error != null ? error : new SQLException(failed.message());
		// the outcome of the target is added by the caller
		PartitionExpiryResult verified = verifyExpiry(context, parent, List.of(target), failed.executedSql(),
				failed.partitions(), failed.deferredByLimit(), cause);
		return new PartitionExpiryResult(verified.status(), verified.failureKind(), verified.sqlState(),
				verified.message(), verified.executedSql(), verified.partitions(), verified.deferredByLimit());
	}

	/** What to do by hand when a detached table is not archived or dropped. */
	private static final String RETIRE_BY_HAND = " Check the table, move or drop it by hand if needed, or fix the run records and run again.";

	/**
	 * Archives, then drops, the tables that sqlapp detached from the table in
	 * earlier runs, after its creation and expiry operations succeeded. Each
	 * table is checked again and changed in its own transaction under the run
	 * lock and a lock on the table itself. A step that does not succeed stops
	 * the later steps of the table.
	 *
	 * @param blocked why nothing may run, or {@code null}
	 */
	private PartitionParentApplyResult retire(Context context, PartitionPolicy policy,
			PartitionParentApplyResult result, String blocked) {
		PartitionExpiry expiry = policy.expiry();
		PartitionExpiryResult archive = expiry.archive() == null ? PartitionExpiryResult.NONE : null;
		PartitionExpiryResult drop = expiry.drop() == null ? PartitionExpiryResult.NONE : null;
		if (blocked == null && context.stopReason != null) {
			blocked = context.stopReason;
		}
		if (blocked == null && !PartitionApplyResult.DEFAULT_SUCCESS.contains(result.status())) {
			blocked = "Detached tables are not archived or dropped because the creation is " + result.status();
		}
		if (blocked == null && (!result.recovery().isSuccessful() || !result.expiry().isSuccessful())) {
			blocked = "Detached tables are not archived or dropped because the "
					+ (!result.recovery().isSuccessful() ? "finish of a pending detach is " + result.recovery().status()
							: "expiry is " + result.expiry().status());
		}
		if (blocked == null && context.options.baseTime() != null) {
			blocked = "An apply with a fixed base time does not archive or drop tables";
		}
		if (blocked == null) {
			blocked = clockProblem(context);
		}
		if (blocked == null && context.records == null) {
			blocked = "There are no run records to find the tables sqlapp detached." + RETIRE_BY_HAND;
		}
		if (blocked == null && !context.run.identity().isComplete()) {
			blocked = "The database is not fully identified, so the run records cannot be matched." + RETIRE_BY_HAND;
		}
		if (blocked != null) {
			return result.withRetirement(
					archive != null ? archive : PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, blocked),
					drop != null ? drop : PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, blocked));
		}
		Set<PartitionExpiry.Action> allowed = context.options.allowedExpiryOperations();
		if (archive == null && !allowed.contains(PartitionExpiry.Action.ARCHIVE)) {
			archive = PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_ALLOWED,
					"The policy archives detached tables, which the apply does not allow (ARCHIVE)");
		}
		if (drop == null && !allowed.contains(PartitionExpiry.Action.DROP)) {
			drop = PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_ALLOWED,
					"The policy drops detached tables, which the apply does not allow (DROP)");
		}
		if (archive != null && drop != null) {
			return result.withRetirement(archive, drop);
		}
		Connection connection = context.connection;
		PartitionApplySupport support = context.support;
		PartitionRetirement.Plan plan;
		ParentTableIdentity parent;
		try {
			support.setTimeouts(connection, context.options.lockTimeout(), context.options.statementTimeout());
			parent = support.resolveParent(connection, result.schemaName(), result.tableName());
			String problem = null;
			PartitionExpiryResult.Status status = PartitionExpiryResult.Status.NOT_APPLIED;
			if (parent == null) {
				problem = "The table is not found";
			} else if (!support.tryLock(connection, parent)) {
				problem = "Another run holds the lock of the table";
				status = PartitionExpiryResult.Status.DEFERRED_CONCURRENT;
			}
			if (problem != null) {
				endTransaction(context);
				PartitionExpiryResult stopped = PartitionExpiryResult.of(status, problem);
				return result.withRetirement(archive != null ? archive : stopped, drop != null ? drop : stopped);
			}
			plan = PartitionRetirement.plan(connection, support, context.dialect.createPartitionDdlFactory(), policy,
					parent, context.run.identity(), context.records, clock.instant(), context.run.runId());
			endTransaction(context);
		} catch (SQLException | RuntimeException e) {
			endTransaction(context);
			SQLException sqlException = findSqlException(e);
			PartitionExpiryResult failed = new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED,
					sqlException != null ? support.classify(sqlException) : FailureKind.OTHER,
					sqlException != null ? sqlException.getSQLState() : null,
					"The detached tables could not be checked: "
							+ (sqlException != null ? sqlException.getMessage() : e.toString()),
					List.of(), List.of(), 0);
			return result.withRetirement(archive != null ? archive : failed, drop != null ? drop : failed);
		}
		if (context.discarded) {
			PartitionExpiryResult stopped = PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
					context.stopReason);
			return result.withRetirement(archive != null ? archive : stopped, drop != null ? drop : stopped);
		}
		String mismatch = retirementApprovalMismatch(context, policy, result, parent, plan);
		if (mismatch != null) {
			PartitionExpiryResult stopped = PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, mismatch);
			return result.withRetirement(archive != null ? archive : stopped, drop != null ? drop : stopped);
		}
		if (archive == null) {
			archive = plan.archiveStopped()
					? stoppedByPlan(plan, plan.archives(), plan.archiveDeferred(), "archive")
					: retireTables(context, result, parent, plan.archives(), plan.archiveDeferred());
		}
		if (drop == null) {
			if (!archive.isSuccessful()) {
				drop = PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED,
						"Detached tables are not dropped because the archive is " + archive.status());
			} else if (context.discarded) {
				drop = PartitionExpiryResult.of(PartitionExpiryResult.Status.NOT_APPLIED, context.stopReason);
			} else if (plan.dropStopped()) {
				drop = stoppedByPlan(plan, plan.drops(), plan.dropDeferred(), "drop");
			} else {
				// the record of the drop keeps the result of the archive
				drop = retireTables(context, result.withRetirement(archive, null), parent, plan.drops(),
						plan.dropDeferred());
			}
		}
		return result.withRetirement(archive, drop);
	}

	private static PartitionExpiryResult stoppedByPlan(PartitionRetirement.Plan plan,
			List<PartitionRetirement.Operation> operations, int deferred, String kind) {
		String errors = plan.issues().stream().filter(PartitionPlanIssue::isError).map(PartitionPlanIssue::message)
				.collect(java.util.stream.Collectors.joining("; "));
		return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
				"Nothing is " + (kind.equals("archive") ? "archived" : "dropped") + ": " + errors + "." + RETIRE_BY_HAND,
				List.of(), operations.stream().map(PartitionRetirement.Operation::qualifiedName).toList(), deferred);
	}

	/**
	 * Compares the archives and drops with an approved plan: the same tables, by
	 * identifier, in the same order.
	 */
	private static String retirementApprovalMismatch(Context context, PartitionPolicy policy,
			PartitionParentApplyResult result, ParentTableIdentity parent, PartitionRetirement.Plan plan) {
		PartitionApprovedPlan approved = context.options.approvedPlan();
		if (approved == null) {
			return null;
		}
		ApprovedParent approvedParent = approved.parent(policy.id());
		if (approvedParent == null) {
			return "The approved plan has no policy " + policy.id();
		}
		if (approvedParent.parent() == null || !approvedParent.parent().equals(parent)) {
			return "The table is not the one of the approved plan";
		}
		if (result.plan() == null
				|| !Objects.equals(approvedParent.policyFingerprint(), result.plan().policyFingerprint())) {
			return "The policy differs from the approved plan";
		}
		if (!PartitionApprovedPlan.retirements(plan).equals(approvedParent.retirementOperations())) {
			return "The detached tables to archive or drop differ from the approved plan; plan again";
		}
		return null;
	}

	/**
	 * Archives or drops tables one at a time, each in its own transaction, and
	 * stops at the first that does not succeed.
	 */
	private PartitionExpiryResult retireTables(Context context, PartitionParentApplyResult result,
			ParentTableIdentity parent, List<PartitionRetirement.Operation> operations, int deferred) {
		List<String> names = operations.stream().map(PartitionRetirement.Operation::qualifiedName).toList();
		if (operations.isEmpty()) {
			return new PartitionExpiryResult(PartitionExpiryResult.Status.NO_CHANGE, null, null, null, List.of(),
					List.of(), deferred);
		}
		List<String> executed = new ArrayList<>();
		List<PartitionExpiryResult.Outcome> outcomes = new ArrayList<>();
		boolean verified = false;
		for (int i = 0; i < operations.size(); i++) {
			PartitionRetirement.Operation operation = operations.get(i);
			PartitionExpiryResult one = retireTable(context, result, parent, operation, executed, names, deferred);
			if (one.status() == PartitionExpiryResult.Status.APPLIED
					|| one.status() == PartitionExpiryResult.Status.VERIFIED_APPLIED) {
				verified |= one.status() == PartitionExpiryResult.Status.VERIFIED_APPLIED;
				outcomes.add(new PartitionExpiryResult.Outcome(operation.tableId(), operation.schemaName(),
						operation.name(), one.status(), clock.instant()));
				if (context.discarded) {
					// a verified commit leaves no connection for the next tables
					return leftAfter(one, names.subList(i + 1, names.size())).withOutcomes(outcomes);
				}
				continue;
			}
			return one.withOutcomes(outcomes);
		}
		return new PartitionExpiryResult(
				verified ? PartitionExpiryResult.Status.VERIFIED_APPLIED : PartitionExpiryResult.Status.APPLIED, null,
				null, null, executed, names, deferred).withOutcomes(outcomes);
	}

	/**
	 * Archives or drops one table: under the run lock, checks the table by its
	 * identifier, locks it, checks it again with the permissions, records the
	 * start, runs the DDL and commits.
	 */
	private PartitionExpiryResult retireTable(Context context, PartitionParentApplyResult result,
			ParentTableIdentity parent, PartitionRetirement.Operation operation, List<String> executed,
			List<String> names, int deferred) {
		Connection connection = context.connection;
		PartitionApplySupport support = context.support;
		boolean archive = operation.action() == PartitionExpiry.Action.ARCHIVE;
		try {
			support.setTimeouts(connection, context.options.lockTimeout(), context.options.statementTimeout());
			ParentTableIdentity again = support.resolveParent(connection, result.schemaName(), result.tableName());
			String problem = null;
			PartitionExpiryResult.Status status = PartitionExpiryResult.Status.NOT_APPLIED;
			if (again == null || again.id() != parent.id()) {
				problem = "The table was replaced";
			} else if (!support.tryLock(connection, parent)) {
				problem = "Another run holds the lock of the table";
				status = PartitionExpiryResult.Status.DEFERRED_CONCURRENT;
			} else {
				problem = retireProblem(connection, support, operation);
				if (problem == null) {
					// before the lock too: taking it needs privileges a user without them lacks
					problem = retirePermissionProblem(connection, support, operation);
				}
				if (problem == null) {
					support.lockTable(connection, operation.schemaName(), operation.name());
					problem = retireProblem(connection, support, operation);
				}
				if (problem == null && archive) {
					PartitionApplySupport.ArchiveCheck check = support.checkArchive(connection, operation.tableId(),
							operation.archiveSchemaName());
					if (!check.isClear()) {
						problem = !check.schemaExists()
								? "The archive schema " + operation.archiveSchemaName() + " does not exist"
								: "Names that the move takes along are used in the schema "
										+ operation.archiveSchemaName() + ": " + check.conflicts();
					}
				}
				if (problem == null) {
					problem = retirePermissionProblem(connection, support, operation);
				}
			}
			if (problem != null) {
				endTransaction(context);
				return new PartitionExpiryResult(status, null, null,
						problem + (status == PartitionExpiryResult.Status.NOT_APPLIED ? "." + RETIRE_BY_HAND : ""),
						executed, names, deferred);
			}
			try {
				context.recorder.retireStarted(context.run, result, parent, operation);
			} catch (IOException e) {
				context.stopReason = "The start of the " + (archive ? "archive" : "drop") + " of "
						+ operation.qualifiedName() + " could not be recorded; the run was stopped";
				endTransaction(context);
				return new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_APPLIED, null, null,
						context.stopReason, executed, names, deferred);
			}
			for (SqlOperation sql : operation.sql()) {
				try (Statement statement = connection.createStatement()) {
					statement.execute(sql.getSqlText());
				}
				executed.add(sql.getSqlText());
			}
		} catch (SQLException | RuntimeException e) {
			endTransaction(context);
			SQLException sqlException = findSqlException(e);
			return new PartitionExpiryResult(PartitionExpiryResult.Status.FAILED,
					sqlException != null ? support.classify(sqlException) : FailureKind.OTHER,
					sqlException != null ? sqlException.getSQLState() : null,
					"The " + (archive ? "archive" : "drop") + " of " + operation.qualifiedName() + " failed: "
							+ (sqlException != null ? sqlException.getMessage() : e.toString()),
					executed, names, deferred);
		}
		try {
			connection.commit();
			transactionEnded(context);
		} catch (SQLException e) {
			discard(context, "the commit result of the " + (archive ? "archive" : "drop") + " of "
					+ operation.qualifiedName() + " is not known");
			return verifyRetire(context, parent, operation, executed, names, deferred, e);
		}
		return new PartitionExpiryResult(PartitionExpiryResult.Status.APPLIED, null, null, null, executed, names,
				deferred);
	}

	private static String retirePermissionProblem(Connection connection, PartitionApplySupport support,
			PartitionRetirement.Operation operation) throws SQLException {
		PermissionCheck permission = support.checkRetirePermissions(connection, operation.tableId(),
				operation.action() == PartitionExpiry.Action.ARCHIVE ? operation.archiveSchemaName() : null);
		if (permission == null || permission.result() != PermissionCheck.Result.GRANTED) {
			return permission == null || permission.message() == null ? "Permissions are not granted"
					: permission.message();
		}
		return null;
	}

	/**
	 * @return why the table does not match the operation, or {@code null}
	 */
	private static String retireProblem(Connection connection, PartitionApplySupport support,
			PartitionRetirement.Operation operation) throws SQLException {
		PartitionApplySupport.TableState state = support.tablesById(connection, List.of(operation.tableId()))
				.get(operation.tableId());
		if (state == null) {
			return "The table " + operation.qualifiedName() + " (identifier " + operation.tableId() + ") is not found";
		}
		if (!Objects.equals(state.schemaName(), operation.schemaName()) || !state.name().equals(operation.name())) {
			return "The table identifier " + operation.tableId() + " is now "
					+ PartitionMaintenance.qualified(state.schemaName(), state.name()) + ", not "
					+ operation.qualifiedName();
		}
		if (!state.isStandalone()) {
			return "The table " + operation.qualifiedName()
					+ " is no longer an ordinary table on its own (a partition, in an inheritance tree or another kind)";
		}
		return null;
	}

	/**
	 * Reads the table again through a new connection after an unknown commit
	 * result, under the run lock, by its identifier.
	 */
	private PartitionExpiryResult verifyRetire(Context context, ParentTableIdentity parent,
			PartitionRetirement.Operation operation, List<String> executed, List<String> names, int deferred,
			SQLException commitError) {
		PartitionExpiryResult uncertain = new PartitionExpiryResult(PartitionExpiryResult.Status.COMMIT_UNCERTAIN,
				context.support.classify(commitError), commitError.getSQLState(),
				"The commit result is not known: " + commitError.getMessage(), executed, names, deferred);
		if (context.reconnect == null || !context.run.identity().isComplete() || !context.released) {
			return uncertain;
		}
		try (Connection connection = context.reconnect.open()) {
			if (!context.run.identity().isSameAs(context.support.identify(connection))) {
				return uncertain;
			}
			connection.setAutoCommit(false);
			try {
				context.support.setTimeouts(connection, context.options.lockTimeout(),
						context.options.statementTimeout());
				if (!context.support.lock(connection, parent, context.options.verificationLockWait())) {
					return uncertain;
				}
				PartitionApplySupport.TableState state = context.support
						.tablesById(connection, List.of(operation.tableId())).get(operation.tableId());
				boolean unchanged = state != null && Objects.equals(state.schemaName(), operation.schemaName())
						&& state.name().equals(operation.name());
				if (operation.action() == PartitionExpiry.Action.ARCHIVE) {
					if (state != null && Objects.equals(state.schemaName(), operation.archiveSchemaName())
							&& state.name().equals(operation.name())) {
						return withStatus(uncertain, PartitionExpiryResult.Status.VERIFIED_APPLIED,
								"The commit result was not known; the table was found in the archive schema");
					}
				} else if (state == null) {
					return withStatus(uncertain, PartitionExpiryResult.Status.VERIFIED_APPLIED,
							"The commit result was not known; the table was found dropped under the run lock");
				}
				if (unchanged) {
					return withStatus(uncertain, PartitionExpiryResult.Status.VERIFIED_NOT_APPLIED,
							"The commit result was not known; the table was found unchanged");
				}
				return withStatus(uncertain, PartitionExpiryResult.Status.NEEDS_REVIEW,
						"The commit result was not known, and the table is now "
								+ (state == null ? "missing"
										: PartitionMaintenance.qualified(state.schemaName(), state.name())));
			} finally {
				try {
					connection.rollback();
				} catch (SQLException e) {
					// the verification connection is closed below
				}
			}
		} catch (SQLException | RuntimeException e) {
			return uncertain;
		}
	}

	/**
	 * Compares the clock of the database, read when the statement runs, with the
	 * clock of the apply around the read. It is checked once a run.
	 *
	 * @return why expiry operations do not run, or {@code null}
	 */
	private String clockProblem(Context context) {
		if (context.clockChecked) {
			return context.clockProblem;
		}
		context.clockChecked = true;
		Duration max = context.options.maxClockSkew();
		try {
			context.support.setTimeouts(context.connection, context.options.lockTimeout(),
					context.options.statementTimeout());
			Instant before = clock.instant();
			Instant database = context.support.currentTime(context.connection);
			Instant after = clock.instant();
			Duration roundTrip = Duration.between(before, after);
			if (roundTrip.isNegative() || roundTrip.compareTo(max) > 0) {
				context.clockProblem = "The clocks cannot be compared: reading the database clock took " + roundTrip;
			} else {
				Duration skew = Duration.between(before.plus(roundTrip.dividedBy(2)), database).abs();
				if (skew.compareTo(max) > 0) {
					context.clockProblem = "The clock of the database differs from the clock of the apply by " + skew
							+ ", more than " + max;
				}
			}
		} catch (SQLException | RuntimeException e) {
			context.clockProblem = "The clock of the database cannot be read: " + e.getMessage();
		}
		endTransaction(context);
		return context.clockProblem;
	}

	/**
	 * Compares the expiry operations with an approved plan. The database state is
	 * compared only when this run created nothing, because the creation of the
	 * same run changes it.
	 */
	private static String expiryApprovalMismatch(Context context, PartitionPolicy policy,
			PartitionPolicyResult current, ParentTableIdentity parent, boolean nothingCreated,
			List<PlannedPartition> detaches) {
		PartitionApprovedPlan approved = context.options.approvedPlan();
		if (approved == null) {
			return null;
		}
		ApprovedParent approvedParent = approved.parent(policy.id());
		if (approvedParent == null) {
			return "The approved plan has no policy " + policy.id();
		}
		if (approvedParent.parent() == null || !approvedParent.parent().equals(parent)) {
			return "The table is not the one of the approved plan";
		}
		if (!Objects.equals(approvedParent.policyFingerprint(), current.policyFingerprint())) {
			return "The policy differs from the approved plan";
		}
		if (nothingCreated && !Objects.equals(approvedParent.stateFingerprint(), current.stateFingerprint())) {
			return "The database state differs from the approved plan; plan again";
		}
		List<ApprovedOperation> approvedDetaches = approvedParent.operations().stream()
				.filter(o -> o.operation() == PartitionApprovedPlan.Operation.DETACH_PARTITION).toList();
		if (!PartitionApprovedPlan.detaches(detaches).equals(approvedDetaches)) {
			return "The partitions to detach differ from the approved plan; plan again";
		}
		return null;
	}

	/**
	 * Reads the partitions again through a new connection after an unknown commit
	 * result. A partition counts as detached only when the same table, by its
	 * identifier, is now an ordinary table.
	 */
	private PartitionExpiryResult verifyExpiry(Context context, ParentTableIdentity parent,
			List<PartitionRunRecorder.DetachTarget> targets, List<String> executed, List<String> names, int deferred,
			SQLException commitError) {
		PartitionExpiryResult uncertain = new PartitionExpiryResult(PartitionExpiryResult.Status.COMMIT_UNCERTAIN,
				context.support.classify(commitError), commitError.getSQLState(),
				"The commit result is not known: " + commitError.getMessage(), executed, names, deferred);
		if (context.reconnect == null || !context.run.identity().isComplete() || !context.released) {
			return uncertain;
		}
		try (Connection connection = context.reconnect.open()) {
			if (!context.run.identity().isSameAs(context.support.identify(connection))) {
				return uncertain;
			}
			connection.setAutoCommit(false);
			try {
				context.support.setTimeouts(connection, context.options.lockTimeout(),
						context.options.statementTimeout());
				if (!context.support.lock(connection, parent, context.options.verificationLockWait())) {
					return uncertain;
				}
				int detached = 0;
				int attached = 0;
				int pending = 0;
				for (PartitionRunRecorder.DetachTarget target : targets) {
					PartitionApplySupport.PartitionState state = context.support.partitionState(connection, parent,
							target.schemaName(), target.name());
					if (state.id() == null || state.id() != target.id()) {
						return withStatus(uncertain, PartitionExpiryResult.Status.NEEDS_REVIEW,
								"The table " + target.name() + " was dropped or replaced");
					}
					if (state.kind() == PartitionApplySupport.PartitionState.Kind.DETACHED) {
						detached++;
					} else if (state.kind() == PartitionApplySupport.PartitionState.Kind.ATTACHED) {
						attached++;
					} else if (state.kind() == PartitionApplySupport.PartitionState.Kind.DETACH_PENDING) {
						pending++;
					} else {
						return withStatus(uncertain, PartitionExpiryResult.Status.NEEDS_REVIEW,
								"The table " + target.name() + " is " + state.kind());
					}
				}
				if (pending > 0 && detached + pending == targets.size()) {
					return withStatus(uncertain, PartitionExpiryResult.Status.PENDING_DETACH,
							"The result was not known; a detach was found pending");
				}
				if (detached == targets.size()) {
					return withStatus(uncertain, PartitionExpiryResult.Status.VERIFIED_APPLIED,
							"The commit result was not known; the partitions were found detached afterwards")
							.withOutcomes(outcomes(targets, PartitionExpiryResult.Status.VERIFIED_APPLIED));
				}
				if (attached == targets.size()) {
					return withStatus(uncertain, PartitionExpiryResult.Status.VERIFIED_NOT_APPLIED,
							"The commit result was not known; the partitions were found attached");
				}
				return withStatus(uncertain, PartitionExpiryResult.Status.NEEDS_REVIEW,
						"Only some of the partitions were found detached");
			} finally {
				try {
					connection.rollback();
				} catch (SQLException e) {
					// the verification connection is closed below
				}
			}
		} catch (SQLException | RuntimeException e) {
			return uncertain;
		}
	}

	/**
	 * A result that ended the loop early: when it succeeded but tables are left
	 * unrun, the whole result is {@code NOT_APPLIED}, so the run fails; the
	 * outcome of each table that was verified stays in the outcomes.
	 *
	 * @param result result of the last table
	 * @param left   tables not run
	 */
	static PartitionExpiryResult leftAfter(PartitionExpiryResult result, List<String> left) {
		if (left.isEmpty() || !result.isSuccessful()) {
			return result;
		}
		return withStatus(result, PartitionExpiryResult.Status.NOT_APPLIED,
				"The connection was discarded after the last table was verified; these tables were not run and are"
						+ " left for the next run: " + String.join(", ", left));
	}

	private static PartitionExpiryResult withStatus(PartitionExpiryResult result, PartitionExpiryResult.Status status,
			String message) {
		return new PartitionExpiryResult(status, result.failureKind(), result.sqlState(),
				message + " (" + result.message() + ")", result.executedSql(), result.partitions(),
				result.deferredByLimit(), result.outcomes());
	}

	private PartitionParentApplyResult verify(Context context, PartitionPolicy policy, PartitionPolicyResult current,
			ParentTableIdentity parent, List<String> executed, SQLException commitError) {
		PartitionParentApplyResult uncertain = result(policy, current, parent, Status.COMMIT_UNCERTAIN,
				context.support.classify(commitError), commitError.getSQLState(),
				"The commit result is not known: " + commitError.getMessage(), executed);
		if (context.reconnect == null || !context.run.identity().isComplete()) {
			return uncertain;
		}
		if (!context.released) {
			// The session of the connection may still be alive with the transaction
			// open, so the state read now does not tell the result.
			return uncertain;
		}
		try (Connection connection = context.reconnect.open()) {
			if (!context.run.identity().isSameAs(context.support.identify(connection))) {
				return uncertain;
			}
			connection.setAutoCommit(false);
			try {
				context.support.setTimeouts(connection, context.options.lockTimeout(),
						context.options.statementTimeout());
				if (!context.support.lock(connection, parent, context.options.verificationLockWait())) {
					return uncertain;
				}
				ParentTableIdentity again = context.support.resolveParent(connection, current.schemaName(),
						current.tableName());
				if (again == null || again.id() != parent.id()) {
					return review(uncertain, "The table was replaced after the commit");
				}
				Catalog catalog = context.loader.load(connection, List.of(policy));
				Table parentTable = table(catalog, current.schemaName(), current.tableName());
				if (parentTable == null) {
					return review(uncertain, "The table cannot be read after the commit");
				}
				List<ExistingPartition> existing = context.inspector.partitionsOf(parentTable, tables(catalog));
				Class<?> keyClass = current.plan().keyClass();
				int present = 0;
				int absent = 0;
				for (PlannedPartition create : current.plan().creates()) {
					ExistingPartition found = existing.stream().filter(
							e -> Objects.equals(e.schemaName(), create.schemaName()) && e.name().equals(create.name()))
							.findFirst().orElse(null);
					if (found == null) {
						absent++;
						continue;
					}
					PartitionBound typed;
					try {
						typed = found.bound().toTyped(List.of(keyClass), parser);
					} catch (IllegalArgumentException e) {
						return review(uncertain, "The bound of " + found.name() + " cannot be read");
					}
					if (typed.type() != PartitionBound.Type.RANGE || !sameBound(typed, create.bound())) {
						return review(uncertain, "The partition " + found.name() + " exists with another bound");
					}
					if (create.defaultRowMove() != null && rowsLeft(context, connection, current, create)) {
						return review(uncertain, "The partition " + found.name()
								+ " exists, and rows of its range are still in the default partition");
					}
					present++;
				}
				int total = current.plan().creates().size();
				if (present == total) {
					return withStatus(uncertain, Status.VERIFIED_APPLIED,
							"The commit result was not known; the planned partitions were found afterwards");
				}
				if (absent == total) {
					PartitionPolicyResult again2 = PartitionMaintenance
							.plan(catalog, List.of(policy), planOptions(context, connection)).results().getFirst();
					if (again2.plan() != null && PartitionApprovedPlan.creates(again2.plan())
							.equals(PartitionApprovedPlan.creates(current.plan()))) {
						return withStatus(uncertain, Status.VERIFIED_NOT_APPLIED,
								"The commit result was not known; the database was found unchanged");
					}
					return review(uncertain, "The database changed in another way after the commit");
				}
				return review(uncertain, "Only some of the planned partitions were found after the commit");
			} finally {
				try {
					connection.rollback();
				} catch (SQLException e) {
					// the verification connection is closed below
				}
			}
		} catch (SQLException | RuntimeException e) {
			return uncertain;
		}
	}

	/**
	 * @return {@code true} unless the default partition is found without rows of
	 *         the range of the partition
	 */
	private static boolean rowsLeft(Context context, Connection connection, PartitionPolicyResult current,
			PlannedPartition create) {
		DefaultPartitionRows.Reader reader = DefaultPartitionRows.reader(connection, context.support,
				context.dialect.createPartitionDdlFactory());
		if (reader == null) {
			return true;
		}
		DefaultRowMove move = create.defaultRowMove();
		if (move.sql() == null) {
			// the split moved the rows with the creation, in one statement
			return false;
		}
		Table parentTable = new Table(current.tableName());
		parentTable.setSchemaName(current.schemaName());
		return reader.count(parentTable,
				new ExistingPartition(move.schemaName(), move.name(), PartitionBound.defaultBound("DEFAULT")),
				current.plan().key(), List.of(create.bound()), 1).getFirst() != 0;
	}

	/** Compares typed bounds on the value order, so date-times with offsets compare on the time line. */
	private static boolean sameBound(PartitionBound a, PartitionBound b) {
		return PartitionBound.compareRow(a.lower(), b.lower()) == 0 && PartitionBound.compareRow(a.upper(), b.upper()) == 0;
	}

	private static Table table(Catalog catalog, String schemaName, String tableName) {
		for (Schema schema : catalog.getSchemas()) {
			if (Objects.equals(schema.getName(), schemaName)) {
				return schema.getTables().get(tableName);
			}
		}
		return null;
	}

	private static List<Table> tables(Catalog catalog) {
		List<Table> tables = new ArrayList<>();
		for (Schema schema : catalog.getSchemas()) {
			tables.addAll(schema.getTables());
		}
		return tables;
	}

	private static PartitionParentApplyResult review(PartitionParentApplyResult uncertain, String message) {
		return withStatus(uncertain, Status.NEEDS_REVIEW, message);
	}

	private static PartitionParentApplyResult withStatus(PartitionParentApplyResult result, Status status,
			String message) {
		return new PartitionParentApplyResult(result.policyId(), result.schemaName(), result.tableName(),
				result.parent(), status, result.failureKind(), result.sqlState(),
				message + " (" + result.message() + ")", result.executedSql(), result.plan(), false);
	}

	private static PartitionParentApplyResult result(PartitionPolicy policy, PartitionPolicyResult plan,
			ParentTableIdentity parent, Status status, FailureKind kind, String sqlState, String message,
			List<String> executed) {
		return new PartitionParentApplyResult(policy.id(), plan == null ? null : plan.schemaName(),
				plan == null ? null : plan.tableName(), parent, status, kind, sqlState, message, executed, plan,
				false);
	}

	private static PartitionParentApplyResult rollback(Context context, PartitionParentApplyResult result) {
		endTransaction(context);
		return result;
	}

	/**
	 * Rolls the transaction back. When the rollback fails, the state of the
	 * connection is not known and the connection is discarded.
	 */
	private static void endTransaction(Context context) {
		if (context.discarded) {
			return;
		}
		try {
			context.connection.rollback();
		} catch (SQLException | RuntimeException e) {
			discard(context, "a rollback failed: " + e.getMessage());
			return;
		}
		transactionEnded(context);
	}

	/**
	 * Lets the dialect release what belongs to the session after a transaction,
	 * such as MySQL named locks. When it fails, the connection is discarded.
	 */
	private static void transactionEnded(Context context) {
		if (context.discarded || context.support == null) {
			return;
		}
		try {
			context.support.transactionEnded(context.connection);
		} catch (SQLException | RuntimeException e) {
			discard(context, "the session locks could not be released: " + e.getMessage());
		}
	}

	/**
	 * Ends the session of a connection whose transaction state is not known,
	 * without commit, and stops the use of it.
	 */
	private static void discard(Context context, String reason) {
		if (context.discarded) {
			return;
		}
		context.discarded = true;
		if (context.stopReason == null) {
			context.stopReason = "The connection was discarded because " + reason + "; the run was stopped";
		}
		boolean ended;
		try {
			context.connection.abort(Runnable::run);
			ended = true;
		} catch (SQLException | RuntimeException | AbstractMethodError e) {
			ended = isClosed(context.connection);
		}
		// Close only a connection whose session has ended: it gives the place in a
		// pool back. Some drivers commit an open transaction on close, so a
		// connection that may still be open is left alone.
		if (ended) {
			try {
				context.connection.close();
				context.released = true;
			} catch (SQLException | RuntimeException e) {
				context.released = isClosed(context.connection);
			}
		}
	}

	private static boolean isClosed(Connection connection) {
		try {
			return connection.isClosed();
		} catch (SQLException | RuntimeException e) {
			return false;
		}
	}

	/**
	 * @return the {@link SQLException} in the causes of an error, such as one
	 *         wrapped by a metadata reader, or {@code null}
	 */
	static SQLException findSqlException(Throwable error) {
		for (Throwable cause = error; cause != null; cause = cause.getCause()) {
			if (cause instanceof SQLException sqlException) {
				return sqlException;
			}
			if (cause.getCause() == cause) {
				break;
			}
		}
		return null;
	}
}
