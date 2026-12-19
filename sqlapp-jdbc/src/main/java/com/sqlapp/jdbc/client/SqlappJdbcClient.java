/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import javax.sql.DataSource;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.SqlParser;
import com.sqlapp.jdbc.sql.SqlRegistry;
import com.sqlapp.jdbc.sql.node.SqlNode;

/**
 * SQL-first JDBC client: ordinary SQL with sqlapp comment templates, typed
 * result mapping, counts and streaming reads.
 *
 * <pre>{@code
 * var jdbc = SqlappJdbcClient.builder(dataSource).build();
 * var query = jdbc.sql("""
 * 		SELECT employee_id, employee_name FROM employee
 * 		WHERE 1 = 1
 * 		/*if departmentId != null*&#47;
 * 		  AND department_id = /*departmentId*&#47;0
 * 		/*end*&#47;
 * 		ORDER BY employee_id
 * 		""").param("departmentId", departmentId).query(EmployeeSummary.class);
 * List<EmployeeSummary> employees = query.list();
 * long count = query.count();
 * }</pre>
 * <p>
 * Object writes use Schema tables and mappings registered on the builder:
 * </p>
 *
 * <pre>{@code
 * var jdbc = SqlappJdbcClient.builder(dataSource).schema(catalog).register(Employee.class).build();
 * WriteResult<Employee> inserted = jdbc.insert(employee); // generated id written back
 * jdbc.update(employee);
 * jdbc.batchMerge(employees); // native UPSERT only
 * }</pre>
 * <p>
 * The client is immutable and thread-safe after {@link Builder#build()}.
 * Creating it performs no SQL or metadata access; the dialect is resolved from
 * driver metadata on first use unless configured explicitly. Statement
 * builders, open streams and evaluated templates are execution-local.
 * </p>
 */
public final class SqlappJdbcClient {

	/** Default fetch size for {@link SqlQuery#stream()}. */
	public static final int DEFAULT_STREAM_FETCH_SIZE = 500;

	private final ConnectionProvider connectionProvider;
	private final Dialect configuredDialect;
	private volatile Dialect resolvedDialect;
	private final ClassLoader resourceClassLoader;
	private final String resourceRoot;
	private final boolean cacheSqlResources;
	private final SqlRegistry includeRegistry;
	private final Converters converters;
	private final ConcurrentMap<Class<?>, ResultTypeMetadata> typeMetadata = new ConcurrentHashMap<>();
	private final ConcurrentMap<ResourceKey, SqlNode> resourceNodes = new ConcurrentHashMap<>();
	private final ExceptionTranslator exceptionTranslator;
	private final Map<Class<?>, EntityBinding> bindings;
	private final ConcurrentMap<Class<?>, EntityBinding> bindingLookup = new ConcurrentHashMap<>();
	private final EntityWriter writer = new EntityWriter(this);
	private final Map<EntityBinding, List<TreePlan.Relationship>> relationships;
	private final ConcurrentMap<EntityBinding, TreePlan> treePlans = new ConcurrentHashMap<>();

	private record ResourceKey(String path, Class<?> dialectClass, Dialect dialect) {
	}

	private SqlappJdbcClient(final Builder builder) {
		this.connectionProvider = builder.connectionProvider;
		this.configuredDialect = builder.dialect;
		this.resourceClassLoader = builder.resourceClassLoader;
		this.resourceRoot = builder.resourceRoot;
		this.cacheSqlResources = builder.cacheSqlResources;
		this.includeRegistry = builder.includeRegistry;
		this.converters = builder.converters;
		this.exceptionTranslator = builder.exceptionTranslator;
		final Map<Class<?>, EntityBinding> compiled = new LinkedHashMap<>();
		for (final EntityMapping<?> mapping : builder.mappings.values()) {
			compiled.put(mapping.type(), EntityBinding.compile(mapping, builder.tables));
		}
		this.bindings = Map.copyOf(compiled);
		final Map<EntityBinding, List<TreePlan.Relationship>> resolved = new LinkedHashMap<>();
		for (final EntityBinding parent : compiled.values()) {
			for (final EntityBinding.DeclaredChildren declaration : parent.declaredChildren()) {
				final EntityBinding child = compiled.get(declaration.childType());
				if (child == null) {
					throw new MappingException("Child type " + declaration.childType().getName() + " declared by "
							+ parent.type().getName() + " is not registered");
				}
				resolved.computeIfAbsent(parent, p -> new ArrayList<>())
						.add(TreePlan.resolve(parent, child, declaration));
			}
		}
		this.relationships = Map.copyOf(resolved);
	}

	/**
	 * A client that acquires a dedicated, owned connection from the data source for
	 * every operation or open stream.
	 */
	public static Builder builder(final DataSource dataSource) {
		return new Builder(ConnectionProvider.of(dataSource));
	}

	/**
	 * A client that borrows the caller's connection and transaction. It never
	 * commits, rolls back, closes or changes settings of the connection.
	 */
	public static Builder builder(final Connection connection) {
		return new Builder(ConnectionProvider.borrowed(connection));
	}

	/**
	 * A client using a custom connection provider, for example a framework
	 * integration.
	 */
	public static Builder builder(final ConnectionProvider connectionProvider) {
		return new Builder(Objects.requireNonNull(connectionProvider, "connectionProvider"));
	}

	/**
	 * Starts a statement from inline SQL text in sqlapp comment-template syntax.
	 */
	public SqlStatement sql(final String sql) {
		return new SqlStatement(this, SqlSource.text(sql));
	}

	/**
	 * Starts a statement from a SQL resource, resolved on the client's class loader
	 * relative to its resource root. The path is used exactly; no extension or
	 * dialect variant is inferred.
	 */
	public SqlStatement sqlResource(final String resourcePath) {
		return new SqlStatement(this, SqlSource.resource(resourcePath));
	}

	/**
	 * Resolves the retrieval profile that {@link SqlQuery#stream()} would select
	 * with the default fetch size. Acquires and releases a connection; executes no
	 * SQL.
	 */
	public StreamingProfile streamingProfile() {
		return withConnection("streamingProfile", lease -> StreamingProfiles.resolve(lease.connection(),
				DEFAULT_STREAM_FETCH_SIZE, StreamingMode.DEFAULT, null));
	}

	/**
	 * The configured dialect, or the dialect resolved from driver metadata. May
	 * acquire a connection on first call.
	 */
	public Dialect dialect() {
		final Dialect dialect = configuredDialect != null ? configuredDialect : resolvedDialect;
		if (dialect != null) {
			return dialect;
		}
		return withConnection("dialect", this::dialect);
	}

	// ---- object writes ---------------------------------------------------------

	/**
	 * Inserts one entity. Database-generated properties must be null; their values
	 * are written back to a mutable entity and returned in the result.
	 */
	public <T> WriteResult<T> insert(final T entity) {
		return insert(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> insert(final T entity, final WriteOptions options) {
		return write(WriteOperation.INSERT, single(entity), options, null);
	}

	/** Inserts entities in JDBC batches; one transaction for the whole call. */
	public <T> WriteResult<T> batchInsert(final Collection<? extends T> entities) {
		return batchInsert(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchInsert(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.INSERT, list(entities), options, null);
	}

	/**
	 * Writes the full state of the mapped non-key columns, nulls included, matching
	 * every primary-key column. It is not a patch: use
	 * {@link #updateColumns(Object, String...)} for partial changes, and for
	 * objects that do not hold complete state. Zero affected rows is reported, not
	 * raised.
	 */
	public <T> WriteResult<T> update(final T entity) {
		return update(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> update(final T entity, final WriteOptions options) {
		return write(WriteOperation.UPDATE, single(entity), options, null);
	}

	/** Updates only the named non-key properties, nulls included. */
	public <T> WriteResult<T> updateColumns(final T entity, final String... properties) {
		return updateColumns(entity, WriteOptions.defaults(), properties);
	}

	public <T> WriteResult<T> updateColumns(final T entity, final WriteOptions options, final String... properties) {
		Objects.requireNonNull(properties, "properties");
		return write(WriteOperation.UPDATE, single(entity), options, new LinkedHashSet<>(Arrays.asList(properties)));
	}

	/** Full-state updates in JDBC batches; one transaction for the whole call. */
	public <T> WriteResult<T> batchUpdate(final Collection<? extends T> entities) {
		return batchUpdate(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchUpdate(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.UPDATE, list(entities), options, null);
	}

	/** Deletes by every primary-key column. Zero affected rows is reported. */
	public <T> WriteResult<T> delete(final T entity) {
		return delete(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> delete(final T entity, final WriteOptions options) {
		return write(WriteOperation.DELETE, single(entity), options, null);
	}

	public <T> WriteResult<T> batchDelete(final Collection<? extends T> entities) {
		return batchDelete(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchDelete(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.DELETE, list(entities), options, null);
	}

	/**
	 * UPSERT with the dialect's native statement on the primary key or
	 * {@link WriteOptions#matchKey(String...)}. Every match-key value must be
	 * non-null. Dialects without a verified native strategy are refused; there is
	 * no SELECT-then-INSERT or UPDATE-then-INSERT fallback.
	 */
	public <T> WriteResult<T> merge(final T entity) {
		return merge(entity, WriteOptions.defaults());
	}

	public <T> WriteResult<T> merge(final T entity, final WriteOptions options) {
		return write(WriteOperation.MERGE, single(entity), options, null);
	}

	/** Batch UPSERT; see {@link #merge(Object)}. */
	public <T> WriteResult<T> batchMerge(final Collection<? extends T> entities) {
		return batchMerge(entities, WriteOptions.defaults());
	}

	public <T> WriteResult<T> batchMerge(final Collection<? extends T> entities, final WriteOptions options) {
		return write(WriteOperation.MERGE, list(entities), options, null);
	}

	// ---- object trees
	// -------------------------------------------------------------

	/**
	 * Inserts a root entity and every descendant reachable through declared child
	 * collections ({@link DbChildren}), parent first. Generated parent keys
	 * propagate to the children. A null or absent child collection inserts no
	 * children; it never deletes anything.
	 */
	public TreeWriteResult insertTree(final Object root) {
		return batchInsertTree(List.of(Objects.requireNonNull(root, "root")), WriteOptions.defaults());
	}

	/** Inserts several root trees; one transaction for the whole call. */
	public TreeWriteResult batchInsertTree(final Collection<?> roots) {
		return batchInsertTree(roots, WriteOptions.defaults());
	}

	/**
	 * Inserts several root trees; {@link WriteOptions#batchSize(int)} sets how many
	 * roots are buffered and executed together.
	 */
	public TreeWriteResult batchInsertTree(final Collection<?> roots, final WriteOptions options) {
		Objects.requireNonNull(roots, "roots");
		final List<Object> list = new ArrayList<>(roots);
		if (list.isEmpty() || list.get(0) == null) {
			throw exceptionTranslator
					.apply(new TreeWriteException("No root entity", WriteException.Reason.INVALID_INPUT, null, null));
		}
		return executeTree(list.get(0).getClass(), options, session -> list.forEach(session::insertGraph));
	}

	/**
	 * Runs the callback with an entity session for the tree below the root type,
	 * then executes every registered insertion and every explicit update or delete
	 * mark in root batches and commits once (or leaves a caller/Spring transaction
	 * pending). The session can create new trees with
	 * {@link EntitySession#newEntity(java.util.function.Supplier)} or traverse
	 * selected rows with {@link EntitySession#select(Class)} and
	 * {@link EntitySession#next(Class)}; the resolved driver profile is reported in
	 * {@link TreeWriteResult#getDiagnostics()}. Traversal with MySQL Connector/J
	 * requires {@code useCursorFetch=true}.
	 *
	 * <pre>{@code
	 * jdbc.execute(Order.class, session -> {
	 * 	Order order = session.newEntity(Order::new);
	 * 	order.setCustomerId(customerId);
	 * 	OrderLine line = session.newEntity(order, OrderLine::new);
	 * 	line.setQuantity(1);
	 * });
	 * }</pre>
	 */
	public TreeWriteResult execute(final Class<?> rootType, final java.util.function.Consumer<EntitySession> work) {
		return execute(rootType, WriteOptions.defaults(), work);
	}

	public TreeWriteResult execute(final Class<?> rootType, final WriteOptions options,
			final java.util.function.Consumer<EntitySession> work) {
		Objects.requireNonNull(rootType, "rootType");
		Objects.requireNonNull(work, "work");
		return executeTree(rootType, options, work::accept);
	}

	TreePlan treePlan(final Class<?> rootType) {
		final EntityBinding root = binding(rootType);
		return treePlans.computeIfAbsent(root, r -> TreePlan.compile(r, relationships));
	}

	private TreeWriteResult executeTree(final Class<?> rootType, final WriteOptions options,
			final java.util.function.Consumer<EntitySession> work) {
		Objects.requireNonNull(options, "options");
		final TreePlan plan;
		try {
			plan = treePlan(rootType);
			if (!options.getUseDatabaseDefault().isEmpty() || !options.getDefaultWhenNull().isEmpty()
					|| options.isPreserveGeneratedValues() || options.isExpectOne()
					|| !options.getMatchKey().isEmpty()) {
				throw new TreeWriteException("Tree writes support only WriteOptions.batchSize",
						WriteException.Reason.INVALID_INPUT, null, null);
			}
		} catch (final RuntimeException e) {
			throw exceptionTranslator.apply(e);
		}
		final String root = plan.root().tableIdentity();
		final List<String> diagnostics = new ArrayList<>();
		diagnostics.add("Root batch size " + options.getBatchSize()
				+ " bounds buffered roots, not the descendants held in memory");
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = connectionProvider.acquireForWrite();
		} catch (final SQLException | RuntimeException e) {
			throw exceptionTranslator.apply(e instanceof SqlappJdbcException ? (SqlappJdbcException) e
					: new TreeWriteException("Cannot acquire a connection for writing: " + e.getMessage(),
							WriteException.Reason.TRANSACTION_REQUIRED, null, e));
		}
		final boolean owns = lease.ownsTransaction();
		boolean restoreAutoCommit = false;
		Throwable failure = null;
		// A failure of the application's callback propagates unchanged.
		boolean callbackFailure = false;
		EntitySession session = null;
		// Until the outcome is known, an owned connection is discarded rather than
		// restored: restoring auto-commit would commit pending work.
		boolean unconfirmed = true;
		TreeWriteResult completed = null;
		try {
			final Connection connection = lease.connection();
			if (connection.getAutoCommit()) {
				if (!owns) {
					throw new TreeWriteException(
							"Writes on a borrowed connection require auto-commit disabled so the"
									+ " caller controls the transaction",
							WriteException.Reason.TRANSACTION_REQUIRED, null, null);
				}
				connection.setAutoCommit(false);
				restoreAutoCommit = true;
			}
			final com.sqlapp.jdbc.sql.JdbcTreeDataSession tree = new com.sqlapp.jdbc.sql.JdbcTreeDataSession(connection,
					plan.tables(), plan::selects, dialect(lease));
			tree.setRootBatchSize(options.getBatchSize());
			tree.setTableOperationMode(com.sqlapp.jdbc.sql.JdbcTreeDataSession.TableOperationMode.NONE);
			final var tableOptions = tree.getTableOptions();
			tableOptions.setCreatedAtColumn(c -> false);
			tableOptions.setUpdatedAtColumn(c -> false);
			tableOptions.setOptimisticLockColumn(c -> false);
			final EntitySession entitySession = new EntitySession(this, plan, tree, connection, diagnostics);
			session = entitySession;
			tree.setAfterTreeBatchHandler(rows -> entitySession.writeBack());
			final com.sqlapp.jdbc.function.SQLConsumer<com.sqlapp.jdbc.sql.JdbcTreeDataSession> treeWork = t -> {
				entitySession.open();
				try {
					work.accept(entitySession);
					entitySession.sealAll();
				} finally {
					entitySession.close();
				}
			};
			final com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult execution = owns ? tree.execute(treeWork)
					: tree.executeInTransaction(treeWork);
			completed = new TreeWriteResult(root, entitySession.generated(), entitySession.entityCount(),
					entitySession.rootCount(), entitySession.updateCount(), entitySession.deleteCount(), execution,
					outcome(execution.remainingTransaction()), diagnostics);
			unconfirmed = false;
		} catch (final TreeWriteException e) {
			// Raised before the tree execution starts, or by the callback; the
			// attached execution evidence, when present, tells how the transaction
			// ended.
			unconfirmed = com.sqlapp.jdbc.sql.JdbcTreeDataExecutionFailure.result(e)
					.map(execution -> outcome(execution.remainingTransaction()) == TransactionOutcome.UNKNOWN)
					.orElse(false);
			failure = e;
		} catch (final SQLException | RuntimeException e) {
			final com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult execution = com.sqlapp.jdbc.sql.JdbcTreeDataExecutionFailure
					.result(e).orElse(null);
			final TransactionOutcome outcome = execution != null ? outcome(execution.remainingTransaction())
					: owns ? TransactionOutcome.ROLLED_BACK : TransactionOutcome.PENDING;
			unconfirmed = outcome == TransactionOutcome.UNKNOWN;
			final boolean commitFailed = owns && execution != null && execution.failure() != null
					&& execution.failure().phase() == com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.Phase.COMMIT;
			final TreeWriteResult partial = session == null ? null
					: new TreeWriteResult(root, session.generated(), session.entityCount(), session.rootCount(),
							session.updateCount(), session.deleteCount(), execution, outcome, diagnostics);
			if (e instanceof EntitySession.SessionFailure sessionFailure) {
				failure = new TreeWriteException(e.getMessage(), sessionFailure.reason, partial,
						sessionFailure.getCause());
				for (final Throwable suppressed : e.getSuppressed()) {
					failure.addSuppressed(suppressed);
				}
			} else if (commitFailed) {
				failure = new TreeWriteException("Commit failed; the transaction outcome is unknown: " + e.getMessage(),
						WriteException.Reason.COMMIT_FAILED, partial, e);
			} else if (e instanceof SQLException || e instanceof SqlappJdbcException) {
				failure = new TreeWriteException(
						"Tree execution failed: " + e.getMessage()
								+ (outcome == TransactionOutcome.PENDING ? "; the caller must roll back its transaction"
										: ""),
						e instanceof MappingException ? WriteException.Reason.INVALID_INPUT
								: WriteException.Reason.EXECUTION_FAILED,
						partial, e);
			} else {
				// The tree execution evidence is attached as a suppressed exception.
				failure = e;
				callbackFailure = true;
			}
		} catch (final Error e) {
			unconfirmed = com.sqlapp.jdbc.sql.JdbcTreeDataExecutionFailure.result(e)
					.map(execution -> outcome(execution.remainingTransaction()) == TransactionOutcome.UNKNOWN)
					.orElse(true);
			failure = e;
		}
		final Throwable cleanup = endLease(lease, restoreAutoCommit, unconfirmed);
		if (failure != null) {
			throw callbackFailure ? (RuntimeException) withCleanup(failure, cleanup) : thrown(failure, cleanup);
		}
		if (cleanup != null) {
			throw exceptionTranslator.apply(new TreeWriteException(
					"The tree write completed with transaction" + " outcome " + completed.getTransactionOutcome()
							+ ", but cleaning up the connection failed: " + cleanup,
					WriteException.Reason.CLEANUP_FAILED, completed, cleanup));
		}
		return completed;
	}

	private static Throwable withCleanup(final Throwable failure, final Throwable cleanup) {
		if (cleanup != null && cleanup != failure) {
			failure.addSuppressed(cleanup);
		}
		return failure;
	}

	/**
	 * The exception to throw for a failure. The cleanup failure is attached before
	 * the translation, which may replace the exception. An Error is thrown as is.
	 */
	private RuntimeException thrown(final Throwable failure, final Throwable cleanup) {
		withCleanup(failure, cleanup);
		if (failure instanceof final Error error) {
			throw error;
		}
		return exceptionTranslator.apply((RuntimeException) failure);
	}

	private static TransactionOutcome outcome(
			final com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.TransactionOutcome outcome) {
		return switch (outcome) {
		case NOT_REQUIRED -> TransactionOutcome.NOT_REQUIRED;
		case COMMITTED -> TransactionOutcome.COMMITTED;
		case ROLLED_BACK -> TransactionOutcome.ROLLED_BACK;
		case PENDING -> TransactionOutcome.PENDING;
		case UNKNOWN -> TransactionOutcome.UNKNOWN;
		};
	}

	private static <T> List<T> single(final T entity) {
		Objects.requireNonNull(entity, "entity");
		return List.of(entity);
	}

	private static <T> List<T> list(final Collection<? extends T> entities) {
		Objects.requireNonNull(entities, "entities");
		return new ArrayList<>(entities);
	}

	private <T> WriteResult<T> write(final WriteOperation operation, final List<T> inputs, final WriteOptions options,
			final Set<String> updateProperties) {
		Objects.requireNonNull(options, "options");
		final EntityBinding binding;
		final EntityWriter.Run<T> run;
		try {
			if (inputs.isEmpty()) {
				throw new WriteException("No inputs", WriteException.Reason.INVALID_INPUT, null, null);
			}
			if (inputs.get(0) == null) {
				throw new WriteException("Input 0 is null", WriteException.Reason.INVALID_INPUT, null, null);
			}
			binding = binding(inputs.get(0).getClass());
			run = new EntityWriter.Run<>(operation, binding);
			try {
				EntityWriter.requireSameBinding(inputs, binding, this::binding);
				EntityWriter.validateOptions(binding, operation, options, updateProperties);
			} catch (final EntityWriter.WriteFailure e) {
				throw new WriteException(e.getMessage(), e.reason, run.result(null), e.getCause());
			}
		} catch (final RuntimeException e) {
			throw exceptionTranslator.apply(e);
		}
		final String identity = operation.name().toLowerCase(java.util.Locale.ROOT) + ":" + binding.tableIdentity();
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = connectionProvider.acquireForWrite();
		} catch (final SQLException | RuntimeException e) {
			throw exceptionTranslator.apply(e instanceof SqlappJdbcException ? (SqlappJdbcException) e
					: new WriteException("Cannot acquire a connection for writing: " + e.getMessage(),
							WriteException.Reason.TRANSACTION_REQUIRED, run.result(null), e));
		}
		final boolean owns = lease.ownsTransaction();
		boolean restoreAutoCommit = false;
		boolean unconfirmed = false;
		boolean committing = false;
		Throwable failure = null;
		WriteResult<T> completed = null;
		try {
			final Connection connection = lease.connection();
			if (connection.getAutoCommit()) {
				if (!owns) {
					throw new EntityWriter.WriteFailure(WriteException.Reason.TRANSACTION_REQUIRED,
							"Writes on a borrowed connection require auto-commit disabled so the caller controls the"
									+ " transaction; start a transaction before writing",
							null);
				}
				connection.setAutoCommit(false);
				restoreAutoCommit = true;
			}
			writer.execute(run, connection, dialect(lease), inputs, options, updateProperties, owns);
			if (owns) {
				committing = true;
				connection.commit();
			}
			completed = run.result(owns ? TransactionOutcome.COMMITTED : TransactionOutcome.PENDING);
		} catch (final SQLException | RuntimeException e) {
			if (committing) {
				unconfirmed = true;
				failure = new WriteException("Commit failed; the transaction outcome is unknown: " + e.getMessage(),
						WriteException.Reason.COMMIT_FAILED, run.result(TransactionOutcome.UNKNOWN), e);
			} else {
				final EntityWriter.WriteFailure writeFailure = e instanceof final EntityWriter.WriteFailure f ? f
						: null;
				final WriteException.Reason reason = writeFailure != null ? writeFailure.reason
						: e instanceof MappingException ? WriteException.Reason.INVALID_INPUT
								: WriteException.Reason.EXECUTION_FAILED;
				final TransactionOutcome outcome = owns ? rollback(lease, e)
						: reason == WriteException.Reason.TRANSACTION_REQUIRED ? TransactionOutcome.NOT_REQUIRED
								: TransactionOutcome.PENDING;
				// An unrestored session setting makes the connection unsafe to reuse.
				unconfirmed = outcome == TransactionOutcome.UNKNOWN || run.sessionStateUnknown;
				failure = new WriteException((writeFailure != null ? e.getMessage() : String.valueOf(e))
						+ (outcome == TransactionOutcome.PENDING ? "; the caller must roll back its transaction" : ""),
						reason, run.result(outcome), writeFailure != null ? e.getCause() : e);
				if (writeFailure != null) {
					for (final Throwable suppressed : e.getSuppressed()) {
						failure.addSuppressed(suppressed);
					}
				}
			}
		} catch (final Error e) {
			failure = e;
			unconfirmed = committing || owns && rollback(lease, e) == TransactionOutcome.UNKNOWN
					|| run.sessionStateUnknown;
		}
		final Throwable cleanup = endLease(lease, restoreAutoCommit, unconfirmed);
		if (failure != null) {
			throw thrown(failure, cleanup);
		}
		if (cleanup != null) {
			throw exceptionTranslator.apply(new WriteException(
					"The write completed with transaction outcome " + completed.getTransactionOutcome()
							+ ", but cleaning up the connection failed: " + cleanup,
					WriteException.Reason.CLEANUP_FAILED, completed, cleanup));
		}
		return completed;
	}

	/**
	 * Ends a lease after a write. An owned connection whose transaction end is
	 * unconfirmed is discarded without restoring auto-commit, which would commit
	 * pending work; otherwise auto-commit is restored when the client changed it
	 * and the lease is released, or discarded when that fails. Returns the first
	 * cleanup failure, or null.
	 */
	static Throwable endLease(final ConnectionProvider.ConnectionLease lease, final boolean restoreAutoCommit,
			final boolean unconfirmed) {
		if (lease.ownsTransaction() && unconfirmed) {
			try {
				lease.discard();
				return null;
			} catch (final SQLException | RuntimeException e) {
				return e;
			}
		}
		Throwable failure = null;
		if (restoreAutoCommit) {
			try {
				lease.connection().setAutoCommit(true);
			} catch (final SQLException | RuntimeException e) {
				failure = e;
			}
		}
		try {
			if (failure == null) {
				lease.release();
			} else {
				// A pool must not hand out a connection left without auto-commit.
				lease.discard();
			}
		} catch (final SQLException | RuntimeException e) {
			if (failure == null) {
				failure = e;
			} else {
				failure.addSuppressed(e);
			}
		}
		return failure;
	}

	private static TransactionOutcome rollback(final ConnectionProvider.ConnectionLease lease,
			final Throwable failure) {
		try {
			lease.connection().rollback();
			return TransactionOutcome.ROLLED_BACK;
		} catch (final SQLException | RuntimeException e) {
			failure.addSuppressed(e);
			return TransactionOutcome.UNKNOWN;
		}
	}

	EntityBinding binding(final Class<?> type) {
		final EntityBinding cached = bindingLookup.get(type);
		if (cached != null) {
			return cached;
		}
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
			final EntityBinding binding = bindings.get(c);
			if (binding != null) {
				bindingLookup.putIfAbsent(type, binding);
				return binding;
			}
		}
		throw new MappingException("No persistence mapping is registered for " + type.getName()
				+ "; call Builder.register(" + type.getSimpleName() + ".class) with its Schema table");
	}

	// ---- internal ------------------------------------------------------------

	ExceptionTranslator exceptionTranslator() {
		return exceptionTranslator;
	}

	ConnectionProvider connectionProvider() {
		return connectionProvider;
	}

	Converters converters() {
		return converters;
	}

	Dialect dialect(final ConnectionProvider.ConnectionLease lease) {
		if (configuredDialect != null) {
			return configuredDialect;
		}
		Dialect dialect = resolvedDialect;
		if (dialect == null) {
			dialect = DialectResolver.getInstance().getDialect(lease.connection());
			if (dialect == null) {
				throw new SqlappJdbcException("Cannot resolve a sqlapp dialect for the connection;"
						+ " add the dialect module to the class path or configure Builder.dialect(...)");
			}
			resolvedDialect = dialect;
		}
		return dialect;
	}

	ResultTypeMetadata metadata(final Class<?> type) {
		return typeMetadata.computeIfAbsent(type, ResultTypeMetadata::of);
	}

	SqlNode parse(final String text, final Dialect dialect, final String sourceIdentity) {
		try {
			final SqlNode node = SqlParser.getInstance().parse(dialect, text);
			if (includeRegistry != null) {
				node.setSqlRegistry(includeRegistry);
			}
			return node;
		} catch (final RuntimeException e) {
			throw new SqlTemplateException("Cannot parse the SQL template: " + e.getMessage(), sourceIdentity, e);
		}
	}

	SqlNode resourceNode(final String path, final Dialect dialect) {
		if (!cacheSqlResources) {
			return parse(loadResource(path), dialect, "resource:" + path);
		}
		return resourceNodes.computeIfAbsent(new ResourceKey(path, dialect.getClass(), dialect),
				key -> parse(loadResource(path), dialect, "resource:" + path));
	}

	private String loadResource(final String path) {
		final String fullPath = resourceRoot + (path.startsWith("/") ? path.substring(1) : path);
		try (InputStream input = resourceClassLoader.getResourceAsStream(fullPath)) {
			if (input == null) {
				throw new SqlTemplateException("SQL resource not found on the class path: " + fullPath,
						"resource:" + path, (Throwable) null);
			}
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		} catch (final IOException e) {
			throw new SqlTemplateException("Cannot read SQL resource " + fullPath, "resource:" + path, e);
		}
	}

	@FunctionalInterface
	interface LeaseCallback<R> {
		R apply(ConnectionProvider.ConnectionLease lease) throws SQLException;
	}

	/**
	 * Runs a non-streaming operation on one lease and releases it, preserving the
	 * primary failure.
	 */
	<R> R withConnection(final String sourceIdentity, final LeaseCallback<R> callback) {
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = connectionProvider.acquire();
		} catch (final SQLException e) {
			throw exceptionTranslator.apply(translate("Cannot acquire a connection", e, sourceIdentity));
		}
		R result = null;
		Throwable failure = null;
		try {
			result = callback.apply(lease);
		} catch (final Error e) {
			failure = e;
		} catch (final SQLException | RuntimeException e) {
			failure = translate("JDBC operation failed", e, sourceIdentity);
		}
		Throwable cleanup = null;
		try {
			lease.release();
		} catch (final SQLException | RuntimeException e) {
			cleanup = e;
		}
		if (failure == null && cleanup != null) {
			failure = translate("Cannot release the connection", cleanup, sourceIdentity);
			cleanup = null;
		}
		if (failure != null) {
			throw thrown(failure, cleanup);
		}
		return result;
	}

	static RuntimeException translate(final String message, final Throwable failure, final String sourceIdentity) {
		if (failure instanceof SqlappJdbcException) {
			return (SqlappJdbcException) failure;
		}
		if (failure instanceof Error) {
			throw (Error) failure;
		}
		if (failure instanceof SQLException) {
			final SQLException sqlException = (SQLException) failure;
			return new SqlappJdbcException(message + ": " + sqlException.getMessage() + " (SQLState="
					+ sqlException.getSQLState() + ", errorCode=" + sqlException.getErrorCode() + ")", sourceIdentity,
					sqlException);
		}
		if (failure instanceof RuntimeException) {
			return (RuntimeException) failure;
		}
		return new SqlappJdbcException(message + ": " + failure, sourceIdentity, failure);
	}

	/**
	 * Builder of {@link SqlappJdbcClient}.
	 */
	public static final class Builder {
		private final ConnectionProvider connectionProvider;
		private Dialect dialect;
		private ClassLoader resourceClassLoader = defaultClassLoader();
		private String resourceRoot = "";
		private boolean cacheSqlResources = true;
		private SqlRegistry includeRegistry;
		private Converters converters = Converters.getDefault();
		private ExceptionTranslator exceptionTranslator = ExceptionTranslator.NONE;
		private final List<Table> tables = new ArrayList<>();
		private final Map<Class<?>, EntityMapping<?>> mappings = new LinkedHashMap<>();

		private Builder(final ConnectionProvider connectionProvider) {
			this.connectionProvider = connectionProvider;
		}

		private static ClassLoader defaultClassLoader() {
			final ClassLoader loader = Thread.currentThread().getContextClassLoader();
			return loader != null ? loader : SqlappJdbcClient.class.getClassLoader();
		}

		/**
		 * Uses this dialect instead of resolving it from driver metadata.
		 */
		public Builder dialect(final Dialect dialect) {
			this.dialect = Objects.requireNonNull(dialect, "dialect");
			return this;
		}

		/** Class loader used for {@link SqlappJdbcClient#sqlResource(String)}. */
		public Builder resourceClassLoader(final ClassLoader classLoader) {
			this.resourceClassLoader = Objects.requireNonNull(classLoader, "classLoader");
			return this;
		}

		/**
		 * Class path prefix prepended to resource paths, for example {@code sql/}.
		 */
		public Builder resourceRoot(final String resourceRoot) {
			Objects.requireNonNull(resourceRoot, "resourceRoot");
			String root = resourceRoot.startsWith("/") ? resourceRoot.substring(1) : resourceRoot;
			if (!root.isEmpty() && !root.endsWith("/")) {
				root = root + "/";
			}
			this.resourceRoot = root;
			return this;
		}

		/**
		 * Whether parsed SQL resources are cached per dialect in this client. Enabled
		 * by default; disable during development to pick up edits.
		 */
		public Builder cacheSqlResources(final boolean cacheSqlResources) {
			this.cacheSqlResources = cacheSqlResources;
			return this;
		}

		/** Registry that resolves {@code include} directives in templates. */
		public Builder includeRegistry(final SqlRegistry registry) {
			this.includeRegistry = Objects.requireNonNull(registry, "registry");
			return this;
		}

		/** Value converters used for result mapping. */
		public Builder converters(final Converters converters) {
			this.converters = Objects.requireNonNull(converters, "converters");
			return this;
		}

		/**
		 * Translates failures before they are thrown, for example into Spring's
		 * DataAccessException hierarchy.
		 */
		public Builder exceptionTranslator(final ExceptionTranslator translator) {
			this.exceptionTranslator = Objects.requireNonNull(translator, "translator");
			return this;
		}

		/**
		 * Registers the tables of a catalog for object mappings. No database metadata
		 * is read; import the Schema explicitly, for example from Schema XML.
		 */
		public Builder schema(final Catalog catalog) {
			Objects.requireNonNull(catalog, "catalog");
			catalog.getSchemas().forEach(this::schema);
			return this;
		}

		/** Registers the tables of a schema for object mappings. */
		public Builder schema(final Schema schema) {
			Objects.requireNonNull(schema, "schema");
			schema.getTables().forEach(this::table);
			return this;
		}

		/** Registers tables for object mappings. */
		public Builder schema(final Table... tables) {
			Objects.requireNonNull(tables, "tables");
			for (final Table table : tables) {
				table(table);
			}
			return this;
		}

		private void table(final Table table) {
			Objects.requireNonNull(table, "table");
			if (!tables.contains(table)) {
				tables.add(table);
			}
		}

		/**
		 * Registers entity types mapped by convention and annotations. Mappings are
		 * compiled and validated by {@link #build()}.
		 */
		public Builder register(final Class<?>... types) {
			Objects.requireNonNull(types, "types");
			for (final Class<?> type : types) {
				register(EntityMapping.of(type));
			}
			return this;
		}

		/** Registers a programmatic mapping, replacing one of the same type. */
		public Builder register(final EntityMapping<?> mapping) {
			Objects.requireNonNull(mapping, "mapping");
			mappings.put(mapping.type(), mapping);
			return this;
		}

		/**
		 * Builds the client, compiling registered mappings against the registered
		 * Schema tables.
		 *
		 * @throws MappingException when a mapping does not resolve unambiguously
		 */
		public SqlappJdbcClient build() {
			return new SqlappJdbcClient(this);
		}
	}
}
