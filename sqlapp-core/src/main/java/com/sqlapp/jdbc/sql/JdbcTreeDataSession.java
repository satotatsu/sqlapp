/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.sql;

import java.sql.Connection;
import java.sql.BatchUpdateException;
import com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.Phase;
import com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.FailureContext;
import com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.TransactionOutcome;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.ColumnSelectionStrategy;
import com.sqlapp.data.db.sql.RowComparisonOperator;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlSignature;
import com.sqlapp.data.db.sql.SqlSignature.ColumnsHolder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.sql.TableOptions;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.IdentityGenerationType;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.RowOperation;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.TableRelationTreeHolder;
import com.sqlapp.data.schemas.TableRelationTreeHolder.TableRelation;
import com.sqlapp.jdbc.function.SQLBiConsumer;
import com.sqlapp.jdbc.function.SQLConsumer;
import com.sqlapp.jdbc.function.SQLTriConsumer;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.SqlBuilder;
import com.sqlapp.util.DbUtils;
import com.sqlapp.util.function.TriConsumer;
import com.sqlapp.util.function.TriFunction;

public class JdbcTreeDataSession implements AutoCloseable {

	private int rootBatchSize = 500;
	/** fetchSize */
	private int fetchSize = rootBatchSize;

	private Dialect dialect;
	private SqlFactoryRegistry sqlFactoryRegistry;
	private final Connection connection;
	private JdbcTreeDataExecutionTracker executionTracker = new JdbcTreeDataExecutionTracker();
	/**
	 * Runs before each commit of this session; a failure rolls the transaction
	 * back.
	 */
	SQLConsumer<Connection> beforeCommit = conn -> {
	};
	private SQLConsumer<Connection> commitHandler = conn -> {
		this.beforeCommit.accept(conn);
		executionTracker.context = new FailureContext(Phase.COMMIT, null, null);
		conn.commit();
		executionTracker.committed();
		executionTracker.business();
	};
	private final TableRelationTreeHolder tableRelationTreeHolder;
	private final CommitCountHolder commitCountHandler = new CommitCountHolder(Long.MAX_VALUE, this.commitHandler);
	private final Map<Column, SequenceGenerator> identitySequenceGenerators = new IdentityHashMap<>();
	private final Map<TableRelation, Object> childSelectContexts = new IdentityHashMap<>();

	private long batchUpdateCounter = 0;

	private SQLTriConsumer<Long, Table, List<Row>> afterRootBatchHandler = (i, t, rows) -> {
	};

	private SQLBiConsumer<Long, Row> afterCommitEveryRootBatchesHandler = (i, t) -> {
	};

	private TriConsumer<Long, Table, List<Row>> beforeRootBatchHandler = (i, t, rows) -> {
	};

	private BiConsumer<Long, Row> beforeCommitEveryRootBatchesHandler = (i, t) -> {
	};

	private TriFunction<Table, SqlType, String, String> sqlHandler = (t, sqlType, sql) -> {
		return sql;
	};

	private Consumer<Row> newRowInitializer = r -> {
	};

	private SQLConsumer<PreparedStatement> preparedStatementBeforeExecuteHandler = statement -> {
	};

	private Function<Table, TableOperationMode> tableOperationMode = t -> TableOperationMode.INSERT;

	public void setPreparedStatementBeforeExecuteHandler(
			SQLConsumer<PreparedStatement> preparedStatementBeforeExecuteHandler) {
		this.preparedStatementBeforeExecuteHandler = preparedStatementBeforeExecuteHandler;
	}

	public void setBeforeRootBatchHandler(TriConsumer<Long, Table, List<Row>> beforeRootBatchHandler) {
		this.beforeRootBatchHandler = beforeRootBatchHandler;
	}

	public void setAfterRootBatchHandler(SQLTriConsumer<Long, Table, List<Row>> afterRootBatchHandler) {
		this.afterRootBatchHandler = afterRootBatchHandler;
	}

	private SQLConsumer<List<Row>> afterTreeBatchHandler = rows -> {
	};

	/**
	 * Runs after a root batch and all its descendant rows were executed, before
	 * the batch commits (when periodic commits apply) and before its rows are
	 * released. Generated keys are assigned to the rows at this point. A failure
	 * fails the execution.
	 *
	 * @param afterTreeBatchHandler receives the root rows of the batch
	 */
	public void setAfterTreeBatchHandler(SQLConsumer<List<Row>> afterTreeBatchHandler) {
		this.afterTreeBatchHandler = java.util.Objects.requireNonNull(afterTreeBatchHandler,
				"afterTreeBatchHandler");
	}

	public void setBeforeCommitEveryRootBatchesHandler(BiConsumer<Long, Row> beforeCommitEveryRootBatchesHandler) {
		this.beforeCommitEveryRootBatchesHandler = beforeCommitEveryRootBatchesHandler;
	}

	public void setAfterCommitEveryRootBatchesHandler(SQLBiConsumer<Long, Row> afterCommitEveryRootBatchesHandler) {
		this.afterCommitEveryRootBatchesHandler = afterCommitEveryRootBatchesHandler;
	}

	public void setTableOperationMode(Function<Table, TableOperationMode> tableOperationMode) {
		this.tableOperationMode = tableOperationMode;
	}

	public void setTableOperationMode(TableOperationMode tableOperationMode) {
		this.tableOperationMode = (t) -> tableOperationMode;
	}

	public void setSqlHandler(TriFunction<Table, SqlType, String, String> sqlHandler) {
		this.sqlHandler = sqlHandler;
	}

	private JdbcTreeDataRestart restart = JdbcTreeDataRestart.none();
	private JdbcTreeDataCheckpointState checkpointState;
	private Object rootSelectContext;
	private String rootSqlText;
	private boolean rootCursorCommitted;
	private boolean rootExhausted;
	private Boolean holdableRootCursor;

	/**
	 * Sets how root processing continues after periodic commits and after an
	 * interrupted execution. Set it before registering the root SELECT.
	 *
	 * @param restart restart policy; {@link JdbcTreeDataRestart#none()} by default
	 */
	public void setRestart(JdbcTreeDataRestart restart) {
		java.util.Objects.requireNonNull(restart, "restart");
		if (borrowedTransaction && restart != JdbcTreeDataRestart.none()) {
			throw new IllegalStateException(RESTART_REJECTED);
		}
		this.restart = restart;
	}

	public JdbcTreeDataRestart getRestart() {
		return restart;
	}

	protected void commitForce() throws SQLException {
		this.commitHandler.accept(connection);
	}

	public JdbcTreeDataSession(Connection connection, List<Table> tables) {
		this(connection, tables, foreignKey -> true);
	}

	public JdbcTreeDataSession(Connection connection, List<Table> tables,
			Predicate<ForeignKeyConstraint> foreignKeyPredicate) {
		this(connection, tables, foreignKeyPredicate, DialectResolver.getInstance().getDialect(connection));
	}

	/** Uses the given dialect instead of resolving one from the connection. */
	public JdbcTreeDataSession(Connection connection, List<Table> tables,
			Predicate<ForeignKeyConstraint> foreignKeyPredicate, Dialect dialect) {
		this.connection = connection;
		this.tableRelationTreeHolder = new TableRelationTreeHolder(tables, foreignKeyPredicate);
		this.dialect = java.util.Objects.requireNonNull(dialect, "dialect");
		this.sqlFactoryRegistry = dialect.createSqlFactoryRegistry();
	}

	public JdbcTreeDataSession(Connection connection, Table... tables) {
		this.connection = connection;
		this.tableRelationTreeHolder = new TableRelationTreeHolder(tables);
		this.dialect = DialectResolver.getInstance().getDialect(connection);
		this.sqlFactoryRegistry = dialect.createSqlFactoryRegistry();
	}

	public void setNewRowInitializer(Consumer<Row> newRowInitializer) {
		this.newRowInitializer = newRowInitializer;
	}

	public TableOptions getTableOptions() {
		return this.sqlFactoryRegistry.getTableOptions();
	}

	/**
	 * @return the rootBatchSize
	 */
	public int getRootBatchSize() {
		return rootBatchSize;
	}

	/**
	 * @param rootBatchSize the batchSize to set
	 */
	public void setRootBatchSize(int rootBatchSize) {
		this.rootBatchSize = rootBatchSize;
	}

	public int getFetchSize() {
		return fetchSize;
	}

	public void setFetchSize(int fetchSize) {
		this.fetchSize = fetchSize;
	}

	/**
	 * Sets the number of completed root JDBC batches between commits.
	 *
	 * @param rootBatchCount root batch count
	 */
	public void setCommitEveryRootBatches(long rootBatchCount) {
		if (borrowedTransaction && rootBatchCount != Long.MAX_VALUE) {
			throw new IllegalStateException(PERIODIC_COMMIT_REJECTED);
		}
		commitCountHandler.setCommitSize(rootBatchCount);
	}

	/**
	 * @return the number of completed root JDBC batches between commits
	 */
	public long getCommitEveryRootBatches() {
		return commitCountHandler.getCommitSize();
	}

	public void select(Table table, String sql, Object context) {
		final TableRelation tableRelation = tableRelationTreeHolder.getTableRelation(table);
		if (tableRelation.isRoot()) {
			final SqlNode sqlNode = SqlParser.getInstance().parse(dialect, SqlType.SELECT_BY_ROW, sql);
			tableRelation.setSelectSqlNode(sqlNode);
			rootSqlText = sql;
			selectRoot(tableRelation, sqlNode, context);
		} else {
			final SqlNode sqlNode = SqlParser.getInstance().parse(dialect, SqlType.SELECT_BY_ROOT_ROWS, sql);
			tableRelation.setSelectRegistered(true);
			tableRelation.setSelectSqlNode(sqlNode);
			childSelectContexts.put(tableRelation, context);
		}
	}

	private void selectRoot(final TableRelation tableRelation, final SqlNode sqlNode, Object context) {
		tableRelation.setSelectRegistered(true);
		rootSelectContext = context;
		tableRelation.setSelectSqlParameters(evaluateRootSelect(tableRelation, sqlNode, rootContext(null)));
		reSelectRoot();
	}

	private SqlParameterCollection evaluateRootSelect(final TableRelation tableRelation, final SqlNode sqlNode,
			final Object context) {
		final Table table = tableRelation.getTable();
		final SqlParameterCollection sqlParameters = this.getTableOptions()
				.useSelectByRowComparisonOperatorStrategy(tbl -> RowComparisonOperator.GREATER_THAN, () -> {
					return sqlNode.eval(context, sqlParam -> {
						sqlParam.setTable(table);
					});
				});
		sqlParameters.fixed();
		return sqlParameters;
	}

	/**
	 * Root SQL context. A {@code Map} context always provides the
	 * {@code checkpoint} variable ({@code null} without checkpoint progress), so
	 * the same root SQL can be registered before or after {@link #setRestart}.
	 */
	@SuppressWarnings("unchecked")
	private Object rootContext(final Map<String, Object> checkpoint) {
		if (rootSelectContext != null && !(rootSelectContext instanceof Map)) {
			if (restart instanceof JdbcTreeDataRestart.Checkpoint) {
				throw new IllegalStateException("Checkpoint restart requires a Map root SELECT context.");
			}
			return rootSelectContext;
		}
		final Map<String, Object> context = rootSelectContext == null ? new LinkedHashMap<>()
				: new LinkedHashMap<>((Map<String, Object>) rootSelectContext);
		if (checkpoint != null || !context.containsKey("checkpoint")) {
			context.put("checkpoint", checkpoint);
		}
		return context;
	}

	protected void reSelectRoot() {
		TableRelation tableRelation = this.tableRelationTreeHolder.getRootTableRelation();
		tableRelation.setResultSet(() -> {
			if (checkpointState != null && tableRelation.getSelectSqlNode() != null) {
				// Each (re)opened root cursor starts after the last processed key.
				tableRelation.setSelectSqlParameters(evaluateRootSelect(tableRelation, tableRelation.getSelectSqlNode(),
						rootContext(checkpointState.variable())));
			}
			final SqlParameterCollection sqlParameters = tableRelation.getSelectSqlParameters();
			final ResultSetHoldability holdability = dialect.supportsHoldCursorsOverCommit(connection)
					? ResultSetHoldability.HOLD_CURSORS_OVER_COMMIT
					: ResultSetHoldability.CLOSE_CURSORS_AT_COMMIT;
			final PreparedStatement statement = sqlParameters.createStatementForQuery(connection,
					dialect.getTreeRootResultSetType(), ResultSetConcurrency.CONCUR_READ_ONLY, holdability);
			statement.setFetchSize(this.getRootBatchSize());
			tableRelation.setSelectStatement(statement);
			preparedStatementBeforeExecuteHandler.accept(statement);
			// tableRelation.getSelectSqlNode().reEval(tableRelation, null);
			tableRelation.getSelectSqlParameters().setBind(tableRelation.getSelectStatement());
			return tableRelation.getSelectStatement().executeQuery();
		}, this.getRootBatchSize(), () -> {
			if (checkpointState != null) {
				checkpointState.validateOrder(tableRelation.getRows());
			}
			for (TableRelation tabRelation : tableRelationTreeHolder) {
				if (tabRelation.isRoot() || !tabRelation.isSelectRegistered()) {
					continue;
				}
				final TableRelation parentTableRelation = tabRelation.getParentTableRelation();
				final List<Row> rows = loadRowDataByRoot(tabRelation);
				final Set<Integer> rowNums = CorrelationStrategy.getRowNoSet(rows);
				setParentRow(tabRelation, rows, rowNums, parentTableRelation.getRows());
				// A custom query may also return rows belonging to other root batches.
				rows.removeIf(row -> row.getParentRow() == null);
				tabRelation.setLoadedRows(rows);
			}
		}, () -> {
			if (tableRelation.isRoot()) {
				executeUpdate(tableRelation);
			}
		});
	}

	public void select(Table table, String sql) {
		select(table, sql, CommonUtils.map());
		// Preserve the implicit root-row context of child SELECTs without an explicit
		// context.
		childSelectContexts.remove(tableRelationTreeHolder.getTableRelation(table));
	}

	public void select(Table table) {
		final TableRelation tableRelation = tableRelationTreeHolder.getTableRelation(table);
		tableRelation.setSelectRegistered(true);
		if (tableRelation.isRoot()) {
			// This entry point scans the root table; an empty key set must not be
			// interpreted as an unrestricted SELECT_BY_ROWS predicate.
			var signature = new SqlSignature(table, table.getRows());
			var orderColumns = getTableOptions().getSelectOrderByColumnsStrategy().apply(table)
					.getWithoutCheck(signature);
			List<SqlNode> sqlNodes = sqlFactoryRegistry.createSql(table, SqlType.SELECT_TABLE).stream()
					.map(operation -> {
						var builder = new SqlBuilder(dialect);
						builder._add(operation.getSqlText());
						if (!orderColumns.getKeyColumns().isEmpty()) {
							builder.lineBreak().orderBy();
							orderColumns.forEachKeyColumn((i, column) -> builder.comma(i > 0).name(column));
						}
						return SqlParser.getInstance().parse(dialect, SqlType.SELECT_TABLE, builder.toString());
					}).toList();
			for (final SqlNode sqlNode : sqlNodes) {
				registerStatementHolder(tableRelation, sqlNode);
			}
			final SqlNode sqlNode = sqlNodes.getFirst();
			// Generated SQL cannot use the checkpoint variable; checkpoint restart rejects
			// it.
			rootSqlText = null;
			selectRoot(tableRelation, sqlNode, CommonUtils.map());
		}
	}

	public boolean next(Table table) throws SQLException {
		final TableRelation tableRelation = tableRelationTreeHolder.getTableRelation(table);
		if (!tableRelation.isSelectRegistered()) {
			throw new IllegalStateException(
					"Table[name=" + table.getName() + "] has not been selected. Call select(table) before next().");
		}
		return next(tableRelation);
	}

	protected boolean isSameConnection(JdbcTreeDataSession session) {
		return this.connection == session.connection;
	}

	protected TableRelation getTableRelation(Table table) {
		final TableRelation tableRelation = tableRelationTreeHolder.getTableRelation(table);
		return tableRelation;
	}

	protected TableRelation getRootTableRelation() {
		final TableRelation tableRelation = tableRelationTreeHolder.getRootTableRelation();
		return tableRelation;
	}

	protected boolean next(final TableRelation tableRelation) throws SQLException {
		requireExecuting();
		if (!tableRelation.isSelectRegistered()) {
			throw new IllegalStateException("Table[name=" + tableRelation.getTable().getName()
					+ "] has not been selected. Call select(table) before next().");
		}
		if (!tableRelation.isRoot()) {
			return tableRelation.next();
		}
		prepareRootRestart(tableRelation);
		if (checkpointState != null && checkpointState.isComplete()) {
			return false;
		}
		if (!externallyManagedCommits && rootCursorCommitted && !tableRelation.hasBufferedRows()) {
			// The commit closed the root cursor: finish the current batch, then
			// re-execute the root SELECT, which continues after processed roots.
			flushRootBatch();
			reSelectRoot();
			rootCursorCommitted = false;
		}
		final boolean next = tableRelation.next();
		if (!next) {
			rootExhausted = true;
		}
		return next;
	}

	private void prepareRootRestart(final TableRelation tableRelation) throws SQLException {
		// A copy session commits and reopens this cursor itself.
		if (holdableRootCursor == null && !externallyManagedCommits) {
			holdableRootCursor = dialect.supportsHoldCursorsOverCommit(connection);
			if (!holdableRootCursor && getCommitEveryRootBatches() != Long.MAX_VALUE && !restart.reopensRootCursor()) {
				throw new IllegalStateException("The JDBC driver closes the root cursor at commit, so periodic commits"
						+ " (commitEveryRootBatches) need JdbcTreeDataRestart.selfExcluding() or checkpoint(...) to"
						+ " re-execute the root SELECT after each commit. Otherwise commit once at the end.");
			}
		}
		if (checkpointState == null && restart instanceof JdbcTreeDataRestart.Checkpoint checkpoint) {
			checkpointState = JdbcTreeDataCheckpointState.load(checkpoint,
					checkpointConnection == null ? connection : checkpointConnection, tableRelation.getTable(),
					rootSqlText);
		}
	}

	/**
	 * Connection whose transaction saves checkpoints; a copy session uses its
	 * target.
	 */
	Connection checkpointConnection;

	/** Checkpoint progress of the current execution, or {@code null}. */
	JdbcTreeDataCheckpointState checkpointState() {
		return checkpointState;
	}

	/** True when the root cursor of the current execution returned its last row. */
	boolean isRootExhausted() {
		return rootExhausted;
	}

	/**
	 * Ensures the final commit includes writes made outside this session's batches.
	 */
	void markPendingCommit() {
		commitCountHandler.countUp();
	}

	TableOperationMode tableOperationMode(Table table) {
		return tableOperationMode.apply(table);
	}

	JdbcTreeDataExecutionResult.Counts executedCounts(Table table, SqlType operation) {
		return executionTracker.executed(table, operation);
	}

	public Row getRow(Table table) throws SQLException {
		requireExecuting();
		final TableRelation tableRelation = tableRelationTreeHolder.getTableRelation(table);
		return tableRelation.get();
	}

	private void setParentRow(final TableRelation tableRelation, final List<Row> rows, final Set<Integer> rowNums,
			final List<Row> parentRows) {
		for (Row parentRow : parentRows) {
			Set<Integer> matchNums = CommonUtils.set();
			for (Integer i : rowNums) {
				Row row = rows.get(i);
				if (tableRelation.matchParentKey(row, parentRow)) {
					row.setParentRow(parentRow);
					matchNums.add(i);
				}
			}
			rowNums.removeAll(matchNums);
		}
	}

	public Row newRow(Table table) throws SQLException {
		requireExecuting();
		final TableRelation tableRelation = tableRelationTreeHolder.getTableRelation(table);
		if (tableRelation.isRoot()) {
			int tableRowSize = tableRelation.getRows().size();
			if (tableRowSize >= this.getRootBatchSize()) {
				executeUpdate(tableRelation);
			}
			tableRowSize = tableRelation.getRows().size();
			final Row row = tableRelation.newRow();
			newRowInitializer.accept(row);
			return row;
		} else {
			final Row row = tableRelation.newRow();
			newRowInitializer.accept(row);
			return row;
		}
	}

	private void initialize(final TableRelation tableRelation, final SqlType sqlType) {
		StatementHolder statementHolder = tableRelation.getStatementHolder(sqlType);
		if (statementHolder == null) {
			List<SqlNode> sqlNodes = sqlFactoryRegistry.createSqlNodes(tableRelation.getTable(), sqlType);
			for (final SqlNode sqlNode : sqlNodes) {
				registerStatementHolder(tableRelation, sqlNode);
			}
			sqlNodes = sqlFactoryRegistry.createSqlNodes(tableRelation, sqlType);
			for (final SqlNode sqlNode : sqlNodes) {
				registerStatementHolder(tableRelation, sqlNode);
			}
		}
	}

	private StatementHolder registerStatementHolder(final TableRelation tableRelation, final SqlNode sqlNode) {
		StatementHolder statementHolder = tableRelation.getStatementHolder(sqlNode.getSqlType());
		if (statementHolder == null) {
			statementHolder = new StatementHolder(sqlNode);
			statementHolder.setSqlHandler((table, sqlType, sql) -> {
				String handledSql = sqlHandler.apply(table, sqlType, sql);
				if (sqlType == SqlType.INSERT_ROWS && dialect.supportsInsertReturningResultSet()) {
					Column identityColumn = table.getColumns().stream().filter(Column::isIdentity).findFirst()
							.orElse(null);
					if (identityColumn != null) {
						handledSql = dialect.handleInsertReturningSql(table, identityColumn, handledSql);
					}
				} else if (sqlType == SqlType.INSERT && dialect.supportsBatchExecuteGeneratedKeysCapture()) {
					Column identityColumn = table.getColumns().stream().filter(Column::isIdentity).findFirst()
							.orElse(null);
					if (identityColumn != null) {
						handledSql = dialect.handleBatchExecuteGeneratedKeysSql(table, identityColumn, handledSql);
					}
				}
				return handledSql;
			});
			tableRelation.addStatementHolder(statementHolder);
		}
		return statementHolder;
	}

	private void executeUpdate(final TableRelation tableRelation) throws SQLException {
		if (tableRelation.getRows().size() == 0) {
			return;
		}
		handleAsBatch(tableRelation, true, new IdentityHashMap<>());
	}

	private boolean rootFinish = true;
	private boolean executing;
	boolean externallyManagedCommits;
	/**
	 * True while {@link #executeInTransaction} runs: settings that need commits of
	 * this session are rejected when they are set, before they can affect SQL.
	 */
	private boolean borrowedTransaction;

	void recordSharedCommit() {
		executionTracker.committed();
	}

	private void requireExecuting() {
		if (!executing) {
			throw new IllegalStateException("Process rows inside JdbcTreeDataSession.execute(work).");
		}
	}

	private void handleAsBatch(final TableRelation tableRelation, boolean root,
			Map<TableRelation, TableOperationMode> modes) throws SQLException {
		Table table = tableRelation.getTable();
		if (root) {
			rootFinish = false;
			beforeRootBatchHandler.accept(this.batchUpdateCounter, table, tableRelation.getRows());
			prepareRowOperations(tableRelation, modes);
			deleteMarkedRows(tableRelation, modes);
		}
		boolean updated = handleStatementHolder(tableRelation, tableRelation.getRows(), modes.get(tableRelation));
		if (root) {
			this.batchUpdateCounter++;
			afterRootBatchHandler.accept(this.batchUpdateCounter, table, tableRelation.getRows());
		}
		setRowValueToChildren(tableRelation);
		for (TableRelation childTableRelation : tableRelation.getChildren()) {
			handleAsBatch(childTableRelation, false, modes);// 再帰的に子供をBATCH UPDATE
		}
		if (root) {
			afterTreeBatchHandler.accept(tableRelation.getRows());
			Row row = CommonUtils.last(tableRelation.getRows());
			executionTracker.completedBatches++;
			boolean checkpointed = false;
			if (checkpointState != null && !externallyManagedCommits) {
				// Saved in the batch's transaction, so the key commits with its changes.
				checkpointState.processed(tableRelation.getRows());
				checkpointed = true;
			}
			if (!externallyManagedCommits && (updated || executionTracker.dirty || checkpointed)) {
				if (commitCountHandler.isCommit()) {
					beforeCommitEveryRootBatchesHandler.accept(commitCountHandler.getCommitCount(), row);
				}
				if (commitCountHandler.commit(connection)) {
					if (Boolean.FALSE.equals(holdableRootCursor) && restart.reopensRootCursor()) {
						rootCursorCommitted = true;
					}
					afterCommitEveryRootBatchesHandler.accept(commitCountHandler.getCommitCount(), row);
				}
			}
			lastRow = row;
			clearRows(tableRelation);
			rootFinish = true;
		}
	}

	private Row lastRow = null;

	private void prepareRowOperations(TableRelation relation, Map<TableRelation, TableOperationMode> modes) {
		final TableOperationMode mode = tableOperationMode.apply(relation.getTable());
		modes.put(relation, mode);
		for (Row row : relation.getRows()) {
			if (row.isDefault()) {
				relation.setRowOperation(row, mode.getRowOperation());
			}
		}
		for (TableRelation child : relation.getChildren()) {
			prepareRowOperations(child, modes);
		}
	}

	private void deleteMarkedRows(TableRelation relation, Map<TableRelation, TableOperationMode> modes)
			throws SQLException {
		// Existing parent keys must be available before child DELETE parameters are
		// bound.
		setRowValueToChildren(relation);
		for (TableRelation child : relation.getChildren()) {
			deleteMarkedRows(child, modes);
		}
		if (modes.get(relation) != TableOperationMode.REPLACE) {
			deleteByRows(relation, relation.getRows().stream().filter(Row::isDelete).toList());
		}
	}

	private void clearRows(final TableRelation tableRelation) {
		tableRelation.getRows().clear();
		for (TableRelation child : tableRelation.getChildren()) {
			clearRows(child);
		}
	}

	private void setRowValueToChildren(final TableRelation tableRelation) {
		for (TableRelation childTableRelation : tableRelation.getChildren()) {
			for (Row childRow : childTableRelation.getRows()) {
				childTableRelation.forEach((i, column, parentColumn) -> {
					final Row parentRow = childRow.getParentRow();
					final Object value = parentRow.get(parentColumn);
					childRow.put(column, value);
				});
			}
		}
	}

	public void readAll() throws SQLException {
		requireExecuting();
		TableRelation rootTableRelation = this.getRootTableRelation();
		readResursive(rootTableRelation, (table, rowNo, row) -> {
		});
	}

	public void readAll(TableRowConsumer consumer) throws SQLException {
		requireExecuting();
		TableRelation rootTableRelation = this.getRootTableRelation();
		readResursive(rootTableRelation, consumer);
	}

	private void readResursive(TableRelation tableRelation, TableRowConsumer consumer) throws SQLException {
		Table table = tableRelation.getTable();
		if (!tableRelation.isSelectRegistered()) {
			return;
		}
		long i = 0;
		while (next(table)) {
			Row row = this.getRow(table);
			consumer.accept(table, i++, row);
			for (TableRelation child : tableRelation.getChildren()) {
				readResursive(child, consumer);
			}
		}
	}

	public void readAll(SQLBiConsumer<Table, Row> consumer) throws SQLException {
		requireExecuting();
		TableRelation rootTableRelation = this.getRootTableRelation();
		readResursive(rootTableRelation, consumer);
	}

	private void readResursive(TableRelation tableRelation, SQLBiConsumer<Table, Row> consumer) throws SQLException {
		Table table = tableRelation.getTable();
		if (!tableRelation.isSelectRegistered()) {
			return;
		}
		while (next(table)) {
			Row row = this.getRow(table);
			consumer.accept(table, row);
			for (TableRelation child : tableRelation.getChildren()) {
				readResursive(child, consumer);
			}
		}
	}

	/**
	 * Releases resources and discards buffered rows without executing SQL or
	 * committing.
	 */
	@Override
	public void close() throws SQLException {
		if (executing) {
			throw new IllegalStateException("Do not close a session inside execute(work).");
		}
		for (TableRelation tableRelation : tableRelationTreeHolder) {
			tableRelation.close();
		}
		identitySequenceGenerators.values().forEach(SequenceGenerator::close);
		identitySequenceGenerators.clear();
		childSelectContexts.clear();
		commitCountHandler.reset();
		checkpointState = null;
		rootCursorCommitted = false;
		rootExhausted = false;
		holdableRootCursor = null;
		lastRow = null;
		batchUpdateCounter = 0;
		rootFinish = true;
	}

	void flushRootBatch() throws SQLException {
		requireExecuting();
		if (!rootFinish) {
			throw new IllegalStateException("A root batch failed; this execution cannot be committed.");
		}
		executeUpdate(tableRelationTreeHolder.getRootTableRelation());
	}

	void finishExecution() throws SQLException {
		requireExecuting();
		if (!rootFinish) {
			throw new IllegalStateException("A root batch failed; this execution cannot be committed.");
		}
		TableRelation rootTableRelation = tableRelationTreeHolder.getRootTableRelation();
		if (!rootTableRelation.getRows().isEmpty()) {
			executeUpdate(rootTableRelation);
		}
		if (checkpointState != null && rootExhausted && !externallyManagedCommits) {
			// Only a fully read root cursor completes the checkpoint; an early exit
			// keeps the last processed key for the next execution.
			checkpointState.completed();
			commitCountHandler.countUp();
		}
		if (!externallyManagedCommits && commitCountHandler.isFinalCommit()) {
			beforeCommitEveryRootBatchesHandler.accept(commitCountHandler.getCommitCount(), this.lastRow);
		}
		if (!externallyManagedCommits && commitCountHandler.finalCommit(connection)) {
			afterCommitEveryRootBatchesHandler.accept(commitCountHandler.getCommitCount(), this.lastRow);
		}
	}

	/**
	 * Runs row processing, flushes and commits on success, and releases resources.
	 * On failure, buffered rows are discarded and uncommitted work is rolled back.
	 * Auto-commit must be disabled. This operation owns the connection transaction;
	 * earlier periodic commits cannot be rolled back. The connection remains open.
	 * Configuration and SELECT registration may be performed before execution. A
	 * session may be configured and executed again after execution completes.
	 *
	 * @param work session configuration and row processing
	 * @return immutable JDBC execution and commit evidence; failures retain this
	 *         evidence through
	 *         {@link JdbcTreeDataExecutionFailure#result(Throwable)}
	 * @throws SQLException if execution, commit or rollback fails
	 */
	public JdbcTreeDataExecutionResult execute(SQLConsumer<JdbcTreeDataSession> work) throws SQLException {
		if (executing) {
			throw new IllegalStateException("JdbcTreeDataSession.execute is already running.");
		}
		if (connection.getAutoCommit()) {
			throw new IllegalStateException("JdbcTreeDataSession.execute requires autoCommit=false.");
		}
		executionTracker = new JdbcTreeDataExecutionTracker();
		executing = true;
		try (this) {
			try {
				work.accept(this);
				finishExecution();
				executionTracker.context = new FailureContext(Phase.CLEANUP, null, null);
			} finally {
				executing = false;
			}
		} catch (SQLException | RuntimeException | Error failure) {
			TransactionOutcome outcome = executionTracker.context.phase() == Phase.COMMIT
					? TransactionOutcome.UNKNOWN : TransactionOutcome.ROLLED_BACK;
			try {
				connection.rollback();
			} catch (SQLException | RuntimeException rollbackFailure) {
				failure.addSuppressed(rollbackFailure);
				outcome = TransactionOutcome.UNKNOWN;
			}
			failure.addSuppressed(new JdbcTreeDataExecutionFailure(executionTracker.snapshot(false, outcome)));
			throw failure;
		}
		return executionTracker.snapshot(true,
				executionTracker.commits == 0 ? TransactionOutcome.NOT_REQUIRED : TransactionOutcome.COMMITTED);
	}

	/**
	 * Runs row processing on a transaction that the caller owns, for example a
	 * model run that commits once after every step. Pending rows are flushed before
	 * this method returns, so later SQL on the connection sees them. It never
	 * commits, rolls back, closes the connection or changes its auto-commit or
	 * isolation; the result reports the transaction as
	 * {@link TransactionOutcome#PENDING}. On failure, session resources are
	 * released and the failure is rethrown with that evidence; the caller must roll
	 * back. Periodic commits, restart modes other than
	 * {@link JdbcTreeDataRestart#none()} and checkpoints need commits of their own,
	 * so they are rejected before any SQL runs, and setting one from the work fails
	 * at the setter call.
	 *
	 * @param work session configuration and row processing
	 * @return execution evidence; nothing in it is committed yet
	 * @throws SQLException if execution fails
	 */
	public JdbcTreeDataExecutionResult executeInTransaction(SQLConsumer<JdbcTreeDataSession> work) throws SQLException {
		if (executing) {
			throw new IllegalStateException("JdbcTreeDataSession is already executing.");
		}
		if (connection.getAutoCommit()) {
			throw new IllegalStateException(
					"JdbcTreeDataSession.executeInTransaction requires the caller's transaction (autoCommit=false).");
		}
		requireNoOwnCommits();
		executionTracker = new JdbcTreeDataExecutionTracker();
		boolean previous = externallyManagedCommits;
		externallyManagedCommits = true;
		borrowedTransaction = true;
		executing = true;
		try (this) {
			try {
				work.accept(this);
				finishExecution();
				executionTracker.context = new FailureContext(Phase.CLEANUP, null, null);
			} finally {
				executing = false;
				borrowedTransaction = false;
				externallyManagedCommits = previous;
			}
		} catch (SQLException | RuntimeException | Error failure) {
			failure.addSuppressed(
					new JdbcTreeDataExecutionFailure(executionTracker.snapshot(false, TransactionOutcome.PENDING)));
			throw failure;
		}
		return executionTracker.snapshot(true, TransactionOutcome.PENDING);
	}

	private static final String PERIODIC_COMMIT_REJECTED = "A session on the caller's transaction cannot commit"
			+ " periodically; remove setCommitEveryRootBatches.";
	private static final String RESTART_REJECTED = "A session on the caller's transaction cannot restart or"
			+ " checkpoint; use JdbcTreeDataRestart.none().";

	private void requireNoOwnCommits() {
		if (getCommitEveryRootBatches() != Long.MAX_VALUE) {
			throw new IllegalStateException(PERIODIC_COMMIT_REJECTED);
		}
		if (restart != JdbcTreeDataRestart.none()) {
			throw new IllegalStateException(RESTART_REJECTED);
		}
	}

	public static enum TableOperationMode {
		NONE {
			@Override
			public RowOperation getRowOperation() {
				return RowOperation.DEFAULT;
			}
		},
		INSERT {
			@Override
			public SqlType[] getSqlTypes() {
				return new SqlType[] { SqlType.INSERT };
			}

			@Override
			public RowOperation getRowOperation() {
				return RowOperation.INSERT;
			}
		},
		INSERT_IGNORE {
			@Override
			public SqlType[] getSqlTypes() {
				return new SqlType[] { SqlType.SELECT_BY_ROWS, SqlType.INSERT };
			}

			@Override
			public RowOperation getRowOperation() {
				return RowOperation.INSERT_IGNORE;
			}
		},
		UPDATE {
			@Override
			public SqlType[] getSqlTypes() {
				return new SqlType[] { SqlType.UPDATE };
			}

			@Override
			public RowOperation getRowOperation() {
				return RowOperation.UPDATE;
			}
		},
		MERGE {
			@Override
			public SqlType[] getSqlTypes() {
				return new SqlType[] { SqlType.UPDATE, SqlType.INSERT };
			}

			@Override
			public RowOperation getRowOperation() {
				return RowOperation.MERGE;
			}
		},
		DELETE {
			@Override
			public SqlType[] getSqlTypes() {
				return new SqlType[] { SqlType.DELETE };
			}

			@Override
			public boolean isDelete() {
				return true;
			}

			@Override
			public RowOperation getRowOperation() {
				return RowOperation.DELETE;
			}
		},
		REPLACE {
			@Override
			public SqlType[] getSqlTypes() {
				return new SqlType[] { SqlType.DELETE_BY_ROOT_ROWS, SqlType.INSERT };
			}

			@Override
			public RowOperation getRowOperation() {
				return RowOperation.INSERT;
			}

			@Override
			public boolean isDelete() {
				return true;
			}
		},;

		public boolean isDelete() {
			return false;
		}

		public RowOperation getRowOperation() {
			return null;
		}

		public SqlType[] getSqlTypes() {
			return new SqlType[0];
		}
	}

	private static final int[] EMPTY_RESULT = new int[0];

	private int[] handleStatement(final TableRelation tableRelation, List<Row> rows, SqlType sqlType)
			throws SQLException {
		if (rows.isEmpty())
			return EMPTY_RESULT;
		executionTracker.sql(tableRelation.getTable(), sqlType);
		int[] result = handleStatementInternal(tableRelation, rows, sqlType);
		executionTracker.business();
		return result;
	}

	private int[] handleStatementInternal(final TableRelation tableRelation, List<Row> rows, SqlType sqlType)
			throws SQLException {
		if (rows.isEmpty()) {
			return EMPTY_RESULT;
		}
		final Table table = tableRelation.getTable();
		final int[] ret = this.getTableOptions().useTableRowStrategy(t -> t == table ? rows : t.getRows(), () -> {
			final Column identityColumn = table.getColumns().stream().filter(Column::isIdentity).findFirst()
					.orElse(null);
			final Column sequenceColumn = table.getColumns().stream()
					.filter(column -> !column.isIdentity() && column.getSequenceName() != null).findFirst()
					.orElse(null);
			final boolean generatedIdentityRequired = sqlType == SqlType.INSERT && identityColumn != null
					&& rows.stream().anyMatch(row -> row.get(identityColumn) == null);
			final int generatedKeysBatchSize = dialect.getMaxGeneratedKeysBatchSize();
			if (generatedIdentityRequired && generatedKeysBatchSize < 1) {
				throw new SQLException(
						"Dialect " + dialect.getProductName() + " cannot map generated identity values for "
								+ identityColumn.getTable().getName() + "." + identityColumn.getName() + ".");
			}
			if (generatedIdentityRequired && rows.size() > generatedKeysBatchSize) {
				final int[] result = new int[rows.size()];
				for (int offset = 0; offset < rows.size(); offset += generatedKeysBatchSize) {
					final int end = Math.min(offset + generatedKeysBatchSize, rows.size());
					final int[] chunkResult = handleStatement(tableRelation, rows.subList(offset, end), sqlType);
					System.arraycopy(chunkResult, 0, result, offset, chunkResult.length);
				}
				return result;
			}
			if (generatedIdentityRequired && dialect.requiresExplicitIdentityValuesForGeneratedKeys()) {
				throw new SQLException(
						"Dialect " + dialect.getProductName() + " cannot return all generated identity values for "
								+ identityColumn.getTable().getName() + "." + identityColumn.getName()
								+ " from a batch safely; provide explicit key values or use a non-identity key column"
								+ " associated with an explicit sequence.");
			}
			final boolean captureGeneratedKeys = generatedIdentityRequired
					&& !dialect.supportsBatchExecuteGeneratedKeys()
					&& dialect.supportsBatchExecuteGeneratedKeysCapture();
			if (captureGeneratedKeys) {
				dialect.prepareBatchExecuteGeneratedKeys(connection, table, identityColumn);
			}
			final boolean identitySequencePreallocated = preallocateGeneratedValues(sqlType,
					identityColumn != null ? identityColumn : sequenceColumn, rows);
			final SqlSignature sqlSignature = tableRelation.getOrCreateSqlSignature(rows);
			sqlSignature.setColumnSelectionStrategy(
					sqlType.getColumnSelectionStrategy(tableRelation.getTable(), this.getTableOptions()));
			final boolean insertReturning = !identitySequencePreallocated && generatedIdentityRequired
					&& dialect.supportsInsertReturningResultSet();
			// The single-row INSERT omits identity columns, so it fits only other columns.
			final boolean insertRows = insertReturning || identitySequencePreallocated
					&& (identityColumn != null || dialect.supportsInsertRowsParameters());
			final SqlType statementSqlType = insertRows ? SqlType.INSERT_ROWS : sqlType;
			StatementHolder holder = tableRelation.getStatementHolder(statementSqlType);
			if (holder == null) {
				initialize(tableRelation, statementSqlType);
				holder = tableRelation.getStatementHolder(statementSqlType);
			}
			if (insertRows) {
				final int parametersPerRow = holder.getParameterCount(sqlSignature, rows.subList(0, 1));
				final int maxRows = parametersPerRow == 0 ? rows.size()
						: dialect.getMaxStatementParameterCount() / parametersPerRow;
				if (maxRows < 1) {
					throw new SQLException(
							"One row requires " + parametersPerRow + " parameters, exceeding the dialect limit of "
									+ dialect.getMaxStatementParameterCount() + " for table " + table.getName() + ".");
				}
				final int[] result = new int[rows.size()];
				for (int offset = 0; offset < rows.size(); offset += maxRows) {
					final int end = Math.min(offset + maxRows, rows.size());
					final List<Row> chunk = rows.subList(offset, end);
					final int[] chunkResult = insertReturning
							? executeInsertReturning(holder, sqlSignature, identityColumn, chunk)
							: executeInsertRows(holder, sqlSignature, chunk);
					System.arraycopy(chunkResult, 0, result, offset, chunkResult.length);
				}
				return result;
			}
			final int rowSize = 1;
			PreparedStatement statement = null;
			for (Row obj : rows) {
				if (holder.getStatement(sqlSignature, rowSize, obj) == null) {
					statement = holder.createStatement(connection, sqlSignature, rowSize, obj,
							generatedIdentityRequired && !captureGeneratedKeys, dialect);
					statement.setFetchSize(fetchSize);
				} else {
					statement = holder.getStatement(sqlSignature, rowSize, obj);
				}
				statement.addBatch();
			}
			preparedStatementBeforeExecuteHandler.accept(statement);
			int[] result;
			try {
				result = statement.executeBatch();
			} catch (BatchUpdateException failure) {
				executionTracker.record(table, sqlType, failure.getUpdateCounts(), rows.size());
				throw failure;
			} catch (SQLException failure) {
				executionTracker.record(table, sqlType, EMPTY_RESULT, rows.size());
				throw failure;
			}
			executionTracker.record(table, sqlType, result, rows.size());
			if (Arrays.stream(result).anyMatch(count -> count == java.sql.Statement.EXECUTE_FAILED)) {
				throw new SQLException("JDBC reported a failed batch entry for table " + table.getName());
			}
			final List<GeneratedKeyInfo> keys;
			final List<Object> capturedKeys;
			if (captureGeneratedKeys) {
				keys = Collections.emptyList();
				capturedKeys = dialect.getBatchExecuteGeneratedKeys(connection, table, identityColumn);
			} else if (generatedIdentityRequired) {
				final List<GeneratedKeyInfo> generatedKeys = JdbcHandlerUtils.getGeneratedKeys(statement, dialect);
				final List<GeneratedKeyInfo> namedKeys = generatedKeys.stream()
						.filter(key -> identityColumn.getName().equalsIgnoreCase(key.getColumnLabel())
								|| identityColumn.getName().equalsIgnoreCase(key.getColumnName()))
						.toList();
				keys = !namedKeys.isEmpty() ? namedKeys
						: generatedKeys.stream().allMatch(key -> key.getColumnNo() == 0) ? generatedKeys
								: Collections.emptyList();
				capturedKeys = Collections.emptyList();
			} else {
				keys = Collections.emptyList();
				capturedKeys = Collections.emptyList();
			}
			statement.clearBatch();
			if (sqlType == SqlType.INSERT) {
				if (!capturedKeys.isEmpty()) {
					int cnt = 0;
					for (int i = 0; i < result.length; i++) {
						if (result[i] > 0) {
							rows.get(i).put(identityColumn, capturedKeys.get(cnt++));
						}
					}
				} else if (!keys.isEmpty()) {
					int cnt = 0;
					for (int i = 0; i < result.length; i++) {
						Row row = rows.get(i);
						if (result[i] > 0) {
							GeneratedKeyInfo generatedKeyInfo = keys.get(cnt++);
							row.put(identityColumn, generatedKeyInfo.getValue());
						}
					}
				}
			}
			return result;
		});
		tableRelation.resetBatchCount();
		return ret;
	}

	private boolean preallocateGeneratedValues(final SqlType sqlType, final Column identityColumn, final List<Row> rows)
			throws SQLException {
		if (sqlType != SqlType.INSERT || identityColumn == null
				|| (identityColumn.isIdentity() && !dialect.supportsIdentitySequencePreallocation())
				|| (!identityColumn.isIdentity() && !dialect.supportsSequencePreallocation())) {
			return false;
		}
		final boolean hasNull = rows.stream().anyMatch(row -> row.get(identityColumn) == null);
		final boolean hasValue = rows.stream().anyMatch(row -> row.get(identityColumn) != null);
		if (hasNull && dialect.requiresIdentitySequenceForGeneratedKeys() && identityColumn.getSequenceName() == null) {
			throw new SQLException("Dialect " + dialect.getProductName()
					+ " cannot return generated identity values for " + identityColumn.getTable().getName() + "."
					+ identityColumn.getName() + "; associate an explicit sequence with the identity column.");
		}
		if ((identityColumn.isIdentity() && identityColumn.getIdentityGenerationType() == IdentityGenerationType.Always)
				|| identityColumn.getSequenceName() == null) {
			return false;
		}
		if (hasNull && hasValue) {
			throw new IllegalArgumentException("Identity column '" + identityColumn.getName()
					+ "' cannot mix default-generated and explicit values in one SQL signature.");
		}
		if (!hasNull) {
			return false;
		}
		final SequenceGenerator generator = identitySequenceGenerators.computeIfAbsent(identityColumn, column -> {
			com.sqlapp.data.schemas.Sequence sequence = column.getSequence();
			if (sequence == null) {
				sequence = new com.sqlapp.data.schemas.Sequence(column.getSequenceName());
				if (column.getTable() != null) {
					sequence.setSchemaName(column.getTable().getSchemaName());
				}
			}
			return new SequenceGenerator(connection, dialect, sequence);
		});
		final List<Object> values = generator.get(rows.size());
		if (values.size() != rows.size()) {
			throw new SQLException("The identity sequence returned " + values.size() + " values for " + rows.size()
					+ " input rows in table " + identityColumn.getTable().getName() + ".");
		}
		for (int i = 0; i < rows.size(); i++) {
			rows.get(i).put(identityColumn, values.get(i));
		}
		return true;
	}

	private int[] executeInsertReturning(final StatementHolder holder, final SqlSignature sqlSignature,
			final Column identityColumn, final List<Row> rows) throws SQLException {
		final int rowSize = rows.size();
		PreparedStatement statement = holder.getStatement(sqlSignature, rowSize, rows);
		if (statement == null) {
			statement = holder.createStatement(connection, sqlSignature, rowSize, rows, false, dialect);
			statement.setFetchSize(fetchSize);
		}
		preparedStatementBeforeExecuteHandler.accept(statement);
		final int[] result = new int[rowSize];
		int index = 0;
		try (ResultSet resultSet = statement.executeQuery()) {
			while (resultSet.next()) {
				if (index >= rowSize) {
					throw new SQLException("The INSERT returned more identity values than input rows for table "
							+ identityColumn.getTable().getName() + ".");
				}
				rows.get(index).put(identityColumn, resultSet.getObject(1));
				result[index++] = 1;
			}
			if (index != rowSize) {
				throw new SQLException("The INSERT returned " + index + " identity values for " + rowSize
						+ " input rows in table " + identityColumn.getTable().getName() + ".");
			}
		} finally {
			executionTracker.record(identityColumn.getTable(), SqlType.INSERT, Arrays.copyOf(result, index), rowSize);
		}
		return result;
	}

	private int[] executeInsertRows(final StatementHolder holder, final SqlSignature sqlSignature, final List<Row> rows)
			throws SQLException {
		final int rowSize = rows.size();
		PreparedStatement statement = holder.getStatement(sqlSignature, rowSize, rows);
		if (statement == null) {
			statement = holder.createStatement(connection, sqlSignature, rowSize, rows, false, dialect);
			statement.setFetchSize(fetchSize);
		}
		preparedStatementBeforeExecuteHandler.accept(statement);
		final int count;
		try {
			count = statement.executeUpdate();
		} catch (SQLException failure) {
			executionTracker.record(rows.getFirst().getTable(), SqlType.INSERT, EMPTY_RESULT, 1);
			throw failure;
		}
		executionTracker.record(rows.getFirst().getTable(), SqlType.INSERT, (long) count);
		if (count != rowSize) {
			throw new SQLException("The INSERT affected " + count + " rows for " + rowSize + " input rows.");
		}
		final int[] result = new int[rowSize];
		Arrays.fill(result, 1);
		return result;
	}

	private boolean handleStatementHolder(final TableRelation tableRelation, List<Row> rows, TableOperationMode mode)
			throws SQLException {
		final SqlSignature sqlSignature = tableRelation.getOrCreateSqlSignature(rows);
		List<Row> filteredRows = rows.stream()
				.filter(row -> row.getParentRow() == null || !row.getParentRow().isDelete()).toList();// 親が削除された行は除外
		if (!tableRelation.isRoot() && sqlSignature.hasEmptyParentKeys()) {
			filteredRows = this.loadParent(tableRelation, filteredRows);// 親を読み込んで存在しない行は除外
		}
		if (filteredRows.isEmpty()) {
			return false;
		}
		final List<Row> insertRows = CommonUtils.list();
		final List<Row> insertIgnoreRows = CommonUtils.list();
		final List<Row> updateRows = CommonUtils.list();
		final List<Row> mergeRows = CommonUtils.list();
		final List<Row> unchangedOrDefault = CommonUtils.list();
		filteredRows.forEach(row -> {
			if (row.isInsert()) {
				insertRows.add(row);
			} else if (row.isInsertIgnore()) {
				insertIgnoreRows.add(row);
			} else if (row.isUpdate()) {
				updateRows.add(row);
			} else if (row.isMerge()) {
				mergeRows.add(row);
			}
			if (row.isUnchanged() || row.isDefault()) {
				unchangedOrDefault.add(row);
			}
		});
		if (mode == TableOperationMode.REPLACE) {
			long ret = deleteByRootRows(tableRelation, rows);
			insertRows.addAll(insertIgnoreRows);
			insertIgnoreRows.clear();
			handleStatement(tableRelation, insertRows, SqlType.INSERT);
			handleStatement(tableRelation, updateRows, SqlType.UPDATE);
			handleMerge(tableRelation, mergeRows);
			return true;
		} else {
			// Explicit deletes have already run in child-first order.
			handleStatement(tableRelation, insertRows, SqlType.INSERT);
			handleInsertIgnore(tableRelation, insertIgnoreRows);
			handleStatement(tableRelation, updateRows, SqlType.UPDATE);
			handleMerge(tableRelation, mergeRows);
			return unchangedOrDefault.isEmpty();
		}
	}

	public List<Row> handleDeleteStatementHolder(final TableRelation tableRelation, List<Row> rows)
			throws SQLException {
		requireExecuting();
		if (tableRelation.isRoot()) {
			handleStatement(tableRelation, rows, SqlType.DELETE);
			return rows;
		} else {
			deleteByRootRows(tableRelation, rows);
			return rows;
		}
	}

	private void handleMerge(final TableRelation tableRelation, List<Row> rows) throws SQLException {
		int[] ret = handleStatement(tableRelation, rows, SqlType.UPDATE);
		List<Row> targetRows = CommonUtils.list();
		for (int i = 0; i < ret.length; i++) {
			if (ret[i] == 0) {
				targetRows.add(rows.get(i));
			}
		}
		handleStatement(tableRelation, targetRows, SqlType.INSERT);
	}

	public List<Row> handleInsertIgnore(final TableRelation tableRelation, List<Row> rows) throws SQLException {
		if (rows.isEmpty()) {
			return Collections.emptyList();
		}
		List<Row> filteredRows;
		if (tableRelation.isRoot()) {
			filteredRows = rows;
		} else {
			filteredRows = loadParent(tableRelation, rows);
		}
		List<Row> targetRows = getNotExistsRows(tableRelation, filteredRows);
		handleStatement(tableRelation, targetRows, SqlType.INSERT);
		return targetRows;
	}

	private long deleteByRootRows(final TableRelation tableRelation, List<Row> rows) throws SQLException {
		final TableRelation rootTableRelation = tableRelation.getRootTableRelation();
		if (tableRelation.isRoot()) {
			return 0;
		}
		List<Row> rootRows = rootTableRelation.getRows();
		if (rootRows.isEmpty()) {
			return 0;
		}
		executionTracker.sql(tableRelation.getTable(), SqlType.DELETE_BY_ROOT_ROWS);
		long update = this.getTableOptions()
				.useTableRowStrategy(t -> t == rootTableRelation.getTable() ? rootRows : t.getRows(), () -> {
					SqlType sqlType = SqlType.DELETE_BY_ROOT_ROWS;
					StatementHolder holder = tableRelation.getStatementHolder(sqlType);
					if (holder == null) {
						initialize(tableRelation, sqlType);
						holder = tableRelation.getStatementHolder(sqlType);
					}
					final SqlSignature parentSqlSignature = rootTableRelation.getOrCreateSqlSignature(rootRows);
					PreparedStatement statement = null;
					if (holder.getStatement(parentSqlSignature, rootRows) == null) {
						statement = holder.createStatement(connection, parentSqlSignature, rootRows.size(), rootRows,
								false, param -> {
									param.setTableRelation(tableRelation);
								});
					} else {
						statement = holder.getStatement(parentSqlSignature, rootRows);
					}
					preparedStatementBeforeExecuteHandler.accept(statement);
					long ret;
					try {
						ret = statement.executeLargeUpdate();
					} catch (SQLException failure) {
						executionTracker.record(tableRelation.getTable(), SqlType.DELETE_BY_ROOT_ROWS, EMPTY_RESULT, 1);
						throw failure;
					}
					executionTracker.record(tableRelation.getTable(), SqlType.DELETE_BY_ROOT_ROWS, ret);
					return ret;
				});
		executionTracker.business();
		return update;
	}

	protected long deleteByRows(final TableRelation tableRelation, List<Row> rows) throws SQLException {
		int[] results = handleStatement(tableRelation, rows, SqlType.DELETE);
		return Arrays.stream(results).asLongStream().sum();
	}

	private List<Row> loadParent(final TableRelation tableRelation, List<Row> rows) throws SQLException {
		final TableRelation parentTableRelation = tableRelation.getParentTableRelation();
		if (parentTableRelation == null) {
			return rows;
		}
		final SqlSignature sqlSignature = tableRelation.getOrCreateSqlSignature(rows);
		if (!sqlSignature.getPrimaryKey().hasKeyFullValues() || !sqlSignature.getUniqueKey().hasKeyFullValues()) {
			SqlSignature parentSqlSignature = parentTableRelation.getSqlSignature();
			if (!parentSqlSignature.getPrimaryKey().hasKeyFullValues()
					|| !sqlSignature.getUniqueKey().hasKeyFullValues()) {
				List<Row> parentRows = loadParentRowDatas(parentTableRelation);
				if (parentRows.isEmpty()) {
					return Collections.emptyList();// 存在しない行で更新をしようとした場合
				}
			}
			ColumnsHolder columnsHolder;
			if (!parentSqlSignature.getPrimaryKey().hasKeyFullValues()) {
				columnsHolder = parentSqlSignature.getPrimaryKey();
			} else {
				columnsHolder = parentSqlSignature.getUniqueKey();
			}
			List<Row> result = CommonUtils.list(rows.size());
			for (Row row : rows) {
				boolean hasNull = false;
				for (Column column : columnsHolder.getNullForeingKeyCommonColumns()) {
					if (row.get(column) == null) {
						hasNull = true;
						break;
					}
				}
				if (!hasNull) {
					result.add(row);
				}
			}
			return result;
		}
		return rows;
	}

	private List<Row> loadRowDataByRoot(final TableRelation tableRelation) throws SQLException {
		SqlType sqlType = SqlType.SELECT_BY_ROOT_ROWS;
		final Table table = tableRelation.getTable();
		final TableRelation rootTableRelation = tableRelation.getRootTableRelation();
		final Table rootTable = rootTableRelation.getTable();
		final List<Row> rootRows = rootTableRelation.getRows();
		final List<Row> rows = this.getTableOptions().useTableRowStrategy(t -> t == rootTable ? rootRows : t.getRows(),
				() -> {
					final ColumnSelectionStrategy columnSelectionStrategy = this.getTableOptions()
							.getLoadDataKeyColumnsMatchingStrategy().apply(rootTable);
					final SqlSignature sqlSignature = rootTableRelation.getOrCreateSqlSignature(rootRows);
					if (tableRelation.getSelectSqlNode() == null) {
						ColumnsHolder columnsHolder = columnSelectionStrategy.get(sqlSignature);
						if (columnsHolder.getKeyColumns().isEmpty()) {
							return Collections.emptyList();// 親レコードが既に存在せずにキーの補填が出来ない場合
						}
					}
					StatementHolder holder = tableRelation.getStatementHolder(sqlType);
					if (holder == null) {
						if (tableRelation.getSelectSqlNode() != null) {
							holder = registerStatementHolder(tableRelation, tableRelation.getSelectSqlNode());
						} else {
							initialize(tableRelation, sqlType);
							holder = tableRelation.getStatementHolder(sqlType);
						}
					}
					final Object context = childSelectContexts.containsKey(tableRelation)
							? childSelectContexts.get(tableRelation)
							: rootRows;
					PreparedStatement statement = holder.getStatement(sqlSignature, rootRows.size(), context);
					if (statement == null) {
						statement = holder.createStatement(connection, sqlSignature, rootRows.size(), context, false,
								params -> {
									params.setTableRelation(tableRelation);
								});
						statement.setFetchSize(fetchSize);
					}
					List<Row> resultSetRows = CommonUtils.list(rootRows.size());
					preparedStatementBeforeExecuteHandler.accept(statement);
					try (ResultSet resultSet = statement.executeQuery()) {
						final ResultSetMetaData metaData = resultSet.getMetaData();
						final int columnCount = metaData.getColumnCount();
						final Column[] resolvedColumns = new Column[columnCount];
						final Set<Column> seen = CommonUtils.set();
						for (int i = 1; i <= columnCount; i++) {
							final String columnName = metaData.getColumnLabel(i);
							Column column = table.getColumns().get(columnName);
							if (column == null && columnName != null) {
								Column match = null;
								for (final Column candidate : table.getColumns()) {
									if (columnName.equalsIgnoreCase(candidate.getName())) {
										if (match != null) {
											match = null;
											break;
										}
										match = candidate;
									}
								}
								column = match;
							}
							if (column != null && !seen.add(column)) {
								throw new SQLException("Duplicate column '" + column.getName()
										+ "' in SELECT result for table " + table.getName()
										+ "; use explicit column aliases");
							}
							resolvedColumns[i - 1] = column;
						}
						while (resultSet.next()) {
							final Row row = table.newRow();
							for (int i = 1; i <= columnCount; i++) {
								final Column column = resolvedColumns[i - 1];
								if (column != null) {
									row.put(column, resultSet.getObject(i));
								}
							}
							resultSetRows.add(row);
						}
					}
					return resultSetRows;
				});
		return rows;
	}

	private List<Row> loadParentRowDatas(final TableRelation tableRelation) throws SQLException {
		SqlType sqlType = SqlType.SELECT_BY_ROWS;
		final Table table = tableRelation.getTable();
		final List<Row> rows = tableRelation.getRows();
		List<Row> parentRows = this.getTableOptions().useTableRowStrategy(t -> t == table ? rows : t.getRows(), () -> {
			final ColumnSelectionStrategy columnSelectionStrategy = this.getTableOptions()
					.getLoadDataKeyColumnsMatchingStrategy().apply(table);
			final SqlSignature sqlSignature = tableRelation.getOrCreateSqlSignature(rows);
			ColumnsHolder columnsHolder = columnSelectionStrategy.get(sqlSignature);
			if (columnsHolder.getKeyColumns().isEmpty()) {
				return Collections.emptyList();// 親レコードが既に存在せずにキーの補填が出来ない場合
			}
			StatementHolder holder = tableRelation.getStatementHolder(sqlType);
			if (holder == null) {
				initialize(tableRelation, sqlType);
				holder = tableRelation.getStatementHolder(sqlType);
			}
			final Set<Integer> rowNums = CorrelationStrategy.getRowNoSet(rows);
			PreparedStatement statement = null;
			if (holder.getStatement(sqlSignature, rows) == null) {
				statement = holder.createStatement(connection, sqlSignature, rows.size(), rows, false, params -> {
					params.setTableRelation(tableRelation);
				});
				statement.setFetchSize(fetchSize);
			} else {
				statement = holder.getStatement(sqlSignature, rows);
			}
			boolean hasResult = false;
			List<Row> resultSetRows = CommonUtils.list(rows.size());
			preparedStatementBeforeExecuteHandler.accept(statement);
			try (ResultSet resultSet = statement.executeQuery()) {
				final ResultSetMetaData metaData = resultSet.getMetaData();
				final Set<String> resultSetColumnNames = DbUtils.getColumnNames(metaData);
				final List<Column> resultSetColumns = resultSetColumnNames.stream()
						.map(name -> table.getColumns().get(name)).toList();
				while (resultSet.next()) {
					hasResult = true;
					final Row compareRow = table.newRow();
					for (String columnName : resultSetColumnNames) {
						compareRow.put(columnName, resultSet.getObject(columnName));
					}
					Row row = columnSelectionStrategy.find(sqlSignature, compareRow, rows, rowNums);
					if (row != null) {
						for (Column column : resultSetColumns) {
							row.put(column, compareRow.get(column));
						}
						resultSetRows.add(row);
					}
				}
			}
			if (hasResult) {
				setRowValueToChildren(tableRelation);
			}
			return resultSetRows;
		});
		return parentRows;
	}

	private List<Row> getNotExistsRows(final TableRelation tableRelation, List<Row> rows) throws SQLException {
		SqlType sqlType = SqlType.SELECT_BY_ROWS;
		final Table table = tableRelation.getTable();
		final List<Row> list = CommonUtils.list();
		final Set<Integer> rowNums = CorrelationStrategy.getRowNoSet(rows);
		this.getTableOptions().useTableRowStrategy(t -> t == table ? rows : t.getRows(), () -> {
			ColumnSelectionStrategy columnSelectionStrategy = this.getTableOptions()
					.getUpdateKeyColumnsMatchingStrategy().apply(table);
			final SqlSignature sqlSignature = tableRelation.getOrCreateSqlSignature(rows);
			sqlSignature.setColumnSelectionStrategy(columnSelectionStrategy);
			PreparedStatement statement = null;
			StatementHolder holder = tableRelation.getStatementHolder(sqlType);
			if (holder == null) {
				initialize(tableRelation, sqlType);
				holder = tableRelation.getStatementHolder(sqlType);
			}
			if (holder.getStatement(sqlSignature, rows) == null) {
				statement = holder.createStatement(connection, sqlSignature, rows.size(), rows, false, params -> {
					params.setTableRelation(tableRelation);
				});
				statement.setFetchSize(fetchSize);
			} else {
				statement = holder.getStatement(sqlSignature, rows);
			}
			preparedStatementBeforeExecuteHandler.accept(statement);
			try (ResultSet resultSet = statement.executeQuery()) {
				final ResultSetMetaData metaData = resultSet.getMetaData();
				final Set<String> resultSetColumnNames = DbUtils.getColumnNames(metaData);
				while (resultSet.next()) {
					final Row compareRow = table.newRow();
					for (String columnName : resultSetColumnNames) {
						compareRow.put(columnName, resultSet.getObject(columnName));
					}
					columnSelectionStrategy.find(sqlSignature, compareRow, rows, rowNums);
				}
			}
			return null;
		});
		for (int i : rowNums) {
			list.add(rows.get(i));
		}
		return list;
	}

	protected Dialect getDialect() {
		return dialect;
	}

	protected Connection getConnection() {
		return connection;
	}

	@FunctionalInterface
	public interface TableRowConsumer {

		void accept(Table table, long rowNo, Row row) throws SQLException;
	}

}
