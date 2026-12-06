package com.sqlapp.data.db.partition;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind;
import com.sqlapp.data.db.partition.PartitionApplySupport.PermissionCheck;
import com.sqlapp.data.db.partition.PartitionApprovedPlan.ApprovedCreate;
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
		List<PartitionParentApplyResult> results = new ArrayList<>();
		try {
			connection.setAutoCommit(false);
			PartitionMaintenanceResult initial;
			try {
				if (support != null) {
					support.setTimeouts(connection, resolved.lockTimeout(), resolved.statementTimeout());
				}
				context.environment = inspector == null ? PartitionEnvironment.UNKNOWN : inspector.observe(connection);
				initial = PartitionMaintenance.plan(loader.load(connection, policies), policies,
						new PartitionPlanOptions(dialect, context.environment, baseTime));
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
			String approvalProblem = approvalProblem(resolved.approvedPlan(), identity);
			for (int i = 0; i < policies.size(); i++) {
				PartitionPolicy policy = policies.get(i);
				PartitionPolicyResult planned = initial.results().get(i);
				PartitionParentApplyResult result;
				if (stopReason != null) {
					result = result(policy, planned, null, Status.NOT_APPLIED, null, null, stopReason, List.of());
				} else if (support == null || inspector == null) {
					result = result(policy, planned, null, Status.NOT_APPLIED, null, null,
							"Applying partition maintenance is not supported for this database", List.of());
				} else if (approvalProblem != null) {
					result = result(policy, planned, null, Status.NOT_APPLIED, null, null, approvalProblem, List.of());
				} else if (planned.status() != PartitionPolicyResult.Status.CHANGES) {
					result = unchangedBeforeLock(context, policy, planned);
				} else {
					result = applyParent(context, policy, planned);
				}
				if (context.stopReason != null && stopReason == null) {
					stopReason = context.stopReason;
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
		if (context.options.approvedPlan() == null || planned.status() != PartitionPolicyResult.Status.NO_CHANGE) {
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

	private PartitionParentApplyResult unchanged(Context context, PartitionPolicy policy,
			PartitionPolicyResult planned, ParentTableIdentity parent) {
		if (planned.status() == PartitionPolicyResult.Status.NO_CHANGE) {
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
		PartitionPolicyResult current = planned;
		ParentTableIdentity parent = null;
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
			if (current.status() != PartitionPolicyResult.Status.CHANGES) {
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
				for (SqlOperation operation : create.sql()) {
					try (Statement statement = connection.createStatement()) {
						statement.execute(operation.getSqlText());
					}
					executed.add(operation.getSqlText());
				}
			}
		} catch (SQLException e) {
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
		} catch (SQLException e) {
			// The transaction may still be open on the server: a later setAutoCommit or
			// commit on this connection could commit it. End the session first.
			discard(context, "the commit result of " + policy.id() + " is not known");
			return verify(context, policy, current, parent, executed, e);
		}
		return result(policy, current, parent, Status.APPLIED, null, null, null, executed);
	}

	private PartitionPolicyResult replan(Context context, Connection connection, PartitionPolicy policy)
			throws SQLException {
		Catalog catalog = context.loader.load(connection, List.of(policy));
		return PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(context.dialect, context.environment, context.run.baseTime())).results()
				.getFirst();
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
		if (!Objects.equals(approvedParent.stateFingerprint(), current.stateFingerprint())) {
			return "The database state differs from the approved plan; plan again";
		}
		List<ApprovedCreate> creates = current.plan() == null ? List.of()
				: PartitionApprovedPlan.creates(current.plan());
		if (!creates.equals(approvedParent.creates())) {
			return "The partitions to create differ from the approved plan; plan again";
		}
		return null;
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
					present++;
				}
				int total = current.plan().creates().size();
				if (present == total) {
					return withStatus(uncertain, Status.VERIFIED_APPLIED,
							"The commit result was not known; the planned partitions were found afterwards");
				}
				if (absent == total) {
					PartitionPolicyResult again2 = PartitionMaintenance.plan(catalog, List.of(policy),
							new PartitionPlanOptions(context.dialect, context.environment, context.run.baseTime()))
							.results().getFirst();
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
