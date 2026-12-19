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

package com.sqlapp.data.schemas;

import java.io.Closeable;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import com.sqlapp.data.db.sql.SqlSignature;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.TableRelationTreeHolder.TableRelation;
import com.sqlapp.data.schemas.function.ForeignKeyColumnForEach;
import com.sqlapp.exceptions.MultipleRootTablesException;
import com.sqlapp.jdbc.function.SQLRunnable;
import com.sqlapp.jdbc.function.SQLSupplier;
import com.sqlapp.jdbc.sql.SqlParameterCollection;
import com.sqlapp.jdbc.sql.StatementHolder;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.AbstractSqlBuilder;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.DoubleKeyMap;
import com.sqlapp.util.FileUtils;
import com.sqlapp.util.SeparatedStringBuilder;
import com.sqlapp.util.ToStringBuilder;
import com.sqlapp.util.TripleKeyMap;

import lombok.Getter;

/**
 * 指定されたテーブル間のリレーションをTreeとして保持します
 */
@Getter
public class TableRelationTreeHolder implements Iterable<TableRelation> {
	private final DoubleKeyMap<String, String, TableRelation> tableMap = CommonUtils.doubleKeyMap();
	private final TripleKeyMap<String, String, String, TableRelation> qualifiedTableMap = CommonUtils.tripleKeyMap();
	private final TableRelation rootTableRelation;

	public DoubleKeyMap<String, String, TableRelation> getRelationTree() {
		return tableMap;
	}

	public TripleKeyMap<String, String, String, TableRelation> getQualifiedRelationTree() {
		return qualifiedTableMap;
	}

	public Optional<TableRelation> findFirst(Predicate<TableRelation> predicate) {
		for (TableRelation tableRelation : qualifiedTableMap.values()) {
			if (predicate.test(tableRelation)) {
				return Optional.of(tableRelation);
			}
		}
		return Optional.empty();
	}

	public TableRelationTreeHolder(Table... tables) {
		this(List.of(tables));
	}

	public TableRelationTreeHolder(Collection<Table> tables) {
		this(tables, foreignKey -> true);
	}

	public TableRelationTreeHolder(Collection<Table> tables, Predicate<ForeignKeyConstraint> foreignKeyPredicate) {
		Objects.requireNonNull(tables, "tables");
		Objects.requireNonNull(foreignKeyPredicate, "foreignKeyPredicate");
		if (tables.isEmpty()) {
			throw new IllegalArgumentException("Table relation tree requires at least one table.");
		}
		for (Table table : tables) {
			Objects.requireNonNull(table, "table");
			if (getTableRelation(table) != null) {
				throw new IllegalArgumentException(
						"Duplicate table identity in relation tree: " + qualifiedName(table));
			}
			final TableRelation tableRelation = new TableRelation(table);
			tableMap.put(table.getSchemaName(), table.getName(), tableRelation);
			qualifiedTableMap.put(table.getCatalogName(), table.getSchemaName(), table.getName(), tableRelation);
		}
		// 対象テーブル内にある親を設定
		for (Table table : tables) {
			final TableRelation tableRelation = getTableRelation(table);
			List<ForeignKeyConstraint> candidates = table.getConstraints()
					.getForeignKeyConstraints(fk -> fk.getRelatedTable() != null
							&& !SchemaUtils.isSameTable(fk.getRelatedTable(), table) && foreignKeyPredicate.test(fk))
					.stream().filter(fk -> getTableRelation(fk.getRelatedTable()) != null).toList();
			if (candidates.size() > 1) {
				throw new IllegalArgumentException(
						"Multiple parent foreign keys remain for table " + qualifiedName(table) + ": "
								+ candidates.stream().map(ForeignKeyConstraint::getName).sorted().toList()
								+ "; select one with foreignKeyPredicate.");
			}
			if (!candidates.isEmpty()) {
				tableRelation.setForeignKeyConstraint(candidates.getFirst());
			}
		}
		// 対象テーブル内にある子を設定
		for (TableRelation tableRelation : this) {
			if (tableRelation.getParent() == null) {
				continue;
			}
			final Table relatedTable = tableRelation.getForeignKeyConstraint().getRelatedTable();
			final TableRelation parentTableRelation = getTableRelation(relatedTable);
			parentTableRelation.addChild(tableRelation);
		}
		List<TableRelation> rootList = CommonUtils.list();
		for (TableRelation tableRelation : this) {
			if (tableRelation.isRoot()) {
				rootList.add(tableRelation);
			}
		}
		if (rootList.size() > 1) {
			Table[] tableArray = rootList.stream().map(tr -> tr.getTable()).toArray(i -> new Table[i]);
			throw new MultipleRootTablesException(tableArray);
		}
		if (rootList.isEmpty()) {
			throw new IllegalArgumentException(
					"Table relation tree contains no root table; " + "check for a cyclic relationship.");
		}
		this.rootTableRelation = rootList.getFirst();
		validateReachability();
	}

	private void validateReachability() {
		Set<TableRelation> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		ArrayDeque<TableRelation> pending = new ArrayDeque<>();
		pending.add(rootTableRelation);
		while (!pending.isEmpty()) {
			TableRelation current = pending.removeFirst();
			if (visited.add(current)) {
				pending.addAll(current.getChildren());
			}
		}
		if (visited.size() != qualifiedTableMap.values().size()) {
			List<String> unreachable = qualifiedTableMap.values().stream()
					.filter(relation -> !visited.contains(relation)).map(relation -> qualifiedName(relation.getTable()))
					.sorted().toList();
			throw new IllegalArgumentException("Table relation tree contains tables unreachable from root; "
					+ "check for a cyclic relationship: " + unreachable);
		}
	}

	private String qualifiedName(Table table) {
		return java.util.stream.Stream.of(table.getCatalogName(), table.getSchemaName(), table.getName())
				.filter(Objects::nonNull).collect(java.util.stream.Collectors.joining("."));
	}

	public TableRelation getTableRelation(Table table) {
		TableRelation relation = qualifiedTableMap.get(table.getCatalogName(), table.getSchemaName(), table.getName());
		if (relation != null) {
			return relation;
		}
		return findFirst(item -> SchemaUtils.isSameTable(item.getTable(), table)).orElse(null);
	}

	public static class TableRelation implements Closeable {
		private TableRelation parentTableRelation;
		private ForeignKeyConstraint foreignKeyConstraint;
		private final Table table;
		private final boolean identity;
		private List<Column> columns;
		private List<Column> relatedColumns;
		private final List<Row> rows = CommonUtils.list();
		private final List<TableRelation> children = CommonUtils.list();
		private long batchCount = 0;
		private final Map<SqlType, StatementHolder> statementHolders = CommonUtils.linkedMap();
		private SqlSignature sqlSignature;
		private SqlParameterCollection selectSqlParameters;
		private PreparedStatement selectStatement = null;
		private boolean selectRegistered = false;
		private SqlNode selectSqlNode = null;
		private boolean deleteOnCascade = false;

		public TableRelation(final Table table) {
			this.table = table;
			final Optional<Column> op = table.getColumns().stream().filter(c -> c.isIdentity()).findFirst();
			this.identity = op.isPresent();
		}

		public Table getTable() {
			return table;
		}

		public void resetBatchCount() {
			batchCount = 0;
		}

		public SqlParameterCollection getSelectSqlParameters() {
			return selectSqlParameters;
		}

		public void setSelectSqlParameters(SqlParameterCollection selectSqlParameters) {
			this.selectSqlParameters = selectSqlParameters;
		}

		public void setSelectStatement(PreparedStatement selectStatement) {
			this.selectStatement = selectStatement;
		}

		public PreparedStatement getSelectStatement() {
			return selectStatement;
		}

		public void setForeignKeyConstraint(ForeignKeyConstraint foreignKeyConstraint) {
			this.foreignKeyConstraint = foreignKeyConstraint;
			columns = foreignKeyConstraint.getColumns();
			relatedColumns = getRelatedColumns(foreignKeyConstraint);
			if (foreignKeyConstraint.getDeleteRule() == CascadeRule.Cascade) {
				this.deleteOnCascade = true;
				return;
			}
			this.deleteOnCascade = false;
		}

		public boolean isDeleteOnCascade() {
			return deleteOnCascade;
		}

		public SqlNode getSelectSqlNode() {
			return selectSqlNode;
		}

		public void setSelectSqlNode(SqlNode selectSqlNode) {
			this.selectSqlNode = selectSqlNode;
		}

		public boolean isSelectRegistered() {
			return selectRegistered;
		}

		public void setSelectRegistered(boolean selectRegistered) {
			this.selectRegistered = selectRegistered;
		}

		private void setParentTableRelation(TableRelation parentTableRelation) {
			this.parentTableRelation = parentTableRelation;
		}

		public void addStatementHolder(StatementHolder statementHolder) {
			statementHolders.put(statementHolder.getSqlNode().getSqlType(), statementHolder);
		}

		public StatementHolder getStatementHolder(SqlType sqlType) {
			return this.statementHolders.get(sqlType);
		}

		public boolean matchParentKey(Row row, Row parentRow) {
			for (int i = 0; i < this.columns.size(); i++) {
				if (!Objects.equals(row.get(columns.get(i)), parentRow.get(relatedColumns.get(i)))) {
					return false;
				}
			}
			return true;
		}

		public void setResultSet(SQLSupplier<ResultSet> resultSetSupplier, int batchSize,
				SQLRunnable afterRootBatchLoaded, SQLRunnable beforeNextRootBatch) {
			this.nextHandler = new ResultSetNextHandler(this, resultSetSupplier, batchSize, afterRootBatchLoaded,
					beforeNextRootBatch);
		}

		public void setLoadedRows(List<Row> rows) {
			this.rows.clear();
			this.rows.addAll(rows);
			this.nextHandler = new ParentListHandler(this, () -> {
			}, () -> {
			});
		}

		private NextHandler nextHandler = null;

		public boolean next() throws SQLException {
			return nextHandler.next();
		}

		/** Whether already loaded rows remain, without advancing a JDBC cursor. */
		public boolean hasBufferedRows() {
			return nextHandler != null && nextHandler.hasBufferedRows();
		}

		public Row get() throws SQLException {
			return nextHandler.get();
		}

		static abstract class NextHandler implements Closeable {

			protected final SQLRunnable beforeNextRootBatch;

			protected final SQLRunnable afterRootBatchLoaded;

			public NextHandler(SQLRunnable afterRootBatchLoaded, SQLRunnable beforeNextRootBatch) {
				this.afterRootBatchLoaded = afterRootBatchLoaded;
				this.beforeNextRootBatch = beforeNextRootBatch;
			}

			public abstract boolean next() throws SQLException;

			public abstract boolean hasBufferedRows();

			public abstract Row get() throws SQLException;

			public abstract void close();
		}

		class ParentListHandler extends NextHandler {
			private int currentIndex = 0;
			private final List<Row> subList = CommonUtils.list();
			private Row currentParentRow;

			@Override
			public boolean hasBufferedRows() {
				return currentIndex < subList.size();
			}

			public ParentListHandler(TableRelation tableRelation, SQLRunnable afterRootBatchLoaded,
					SQLRunnable beforeNextRootBatch) {
				super(afterRootBatchLoaded, beforeNextRootBatch);
			}

			private boolean loadSubList() throws SQLException {
				final Row parentRow = getParentTableRelation().getRow();
				if (parentRow == currentParentRow) {
					return false;
				}
				subList.clear();
				for (Row row : rows) {
					if (row.getParentRow() == parentRow) {
						subList.add(row);
					}
				}
				currentParentRow = parentRow;
				return true;
			}

			@Override
			public boolean next() throws SQLException {
				if (loadSubList()) {
					currentIndex = 0;
				}
				return currentIndex < subList.size();
			}

			@Override
			public Row get() throws SQLException {
				final Row row = subList.get(currentIndex++);
				setRow(row);
				return row;
			}

			@Override
			public void close() {
			}
		}

		class ResultSetNextHandler extends NextHandler {
			public ResultSetNextHandler(TableRelation tableRelation, SQLSupplier<ResultSet> resultSetSupplier,
					int batchSize, SQLRunnable afterRootBatchLoaded, SQLRunnable beforeNextRootBatch) {
				super(afterRootBatchLoaded, beforeNextRootBatch);
				this.resultSetSupplier = resultSetSupplier;
				this.batchSize = batchSize;
			}

			private final int batchSize;
			private final SQLSupplier<ResultSet> resultSetSupplier;
			private ResultSet resultSet = null;
			private int currentIndex = 0;
			private boolean resultSetNext = true;
			private final List<Row> loadedList = CommonUtils.list();
			private final List<Column> resultSetColumns = CommonUtils.list();

			@Override
			public boolean hasBufferedRows() {
				return currentIndex < rows.size() || !loadedList.isEmpty();
			}

			@Override
			public boolean next() throws SQLException {
				if (currentIndex < getRows().size()) {
					return true;
				}
				if (!resultSetNext) {
					return false;
				}
				readFromResultSet();
				currentIndex = 0;
				// Reaching EOF does not discard the final, partially filled batch.
				return !loadedList.isEmpty();
			}

			@Override
			public Row get() throws SQLException {
				if (!loadedList.isEmpty()) {
					if (!rows.isEmpty()) {
						beforeNextRootBatch.run();
					}
					rows.clear();
					rows.addAll(loadedList);
					if (!rows.isEmpty()) {
						afterRootBatchLoaded.run();
					}
					loadedList.clear();
				}
				Row row = rows.get(currentIndex++);
				setRow(row);
				return row;
			}

			private void readFromResultSet() throws SQLException {
				if (this.resultSet == null) {
					this.resultSet = this.resultSetSupplier.get();
				}
				if (resultSetColumns.isEmpty()) {
					ResultSetMetaData metadata = resultSet.getMetaData();
					int count = metadata.getColumnCount();
					java.util.Set<Column> seen = new java.util.HashSet<>();
					for (int i = 1; i <= count; i++) {
						String name = metadata.getColumnLabel(i);
						Column column = table.getColumns().get(name);
						if (column == null && name != null) {
							Column match = null;
							for (Column candidate : table.getColumns()) {
								if (name.equalsIgnoreCase(candidate.getName())) {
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
						resultSetColumns.add(column);
					}
				}
				loadedList.clear();
				int i = 0;
				boolean hasNext = false;
				while (resultSet.next()) {
					Row row = table.newRow();
					if (table.getDialect().getCorrelationStrategy().isReturnSourceRowid()) {
						// for SQL Server
						SchemaUtils.setInternalRowId(row, (int) batchCount);
					}
					boolean isDeleted = false;
					if (parentTableRelation != null) {
						Row parentRow = parentTableRelation.getRow();
						row.setParentRow(parentRow);
						if (parentRow.isDelete() && isDeleteOnCascade()) {
							isDeleted = true;
						}
					}
					for (int j = 0; j < resultSetColumns.size(); j++) {
						Column column = resultSetColumns.get(j);
						if (column == null) {
							continue;
						}
						row.put(column, resultSet.getObject(j + 1));
					}
					if (!isDeleted) {
						loadedList.add(row);
					}
					i++;
					if (i >= batchSize) {
						hasNext = true;
						break;
					}
				}
				this.resultSetNext = hasNext;
				if (!hasNext) {
					close();
				}
			}

			@Override
			public void close() {
				FileUtils.close(resultSet);
			}
		}

		public TableRelation getParentTableRelation() {
			return this.parentTableRelation;
		}

		public TableRelation getRootTableRelation() {
			TableRelation current = this.getParentTableRelation();
			if (current == null) {
				return this;
			}
			while (true) {
				if (current.getParentTableRelation() == null) {
					return current;
				}
				current = current.getParentTableRelation();
			}
		}

		public List<TableRelation> getParentTableRelations() {
			if (this.getParentTableRelation() == null) {
				return Collections.emptyList();
			}
			List<TableRelation> list = CommonUtils.list();
			@SuppressWarnings("resource")
			TableRelation current = this;
			while (true) {
				TableRelation rel = current.getParentTableRelation();
				if (rel != null) {
					list.add(rel);
					current = rel;
				} else {
					break;
				}
			}
			return list;
		}

		private List<Column> getRelatedColumns(ForeignKeyConstraint foreignKeyConstraint) {
			final Table table = foreignKeyConstraint.getRelatedTable();
			final List<Column> columns = foreignKeyConstraint.getRelatedColumns().stream()
					.map(rc -> table.getColumns().get(rc.getName())).toList();
			return columns;
		}

		public void forEach(ForeignKeyColumnForEach cons) {
			if (this.getColumns() == null) {
				return;
			}
			for (int i = 0; i < this.columns.size(); i++) {
				cons.consume(i, this.getColumns().get(i), this.getRelatedColumns().get(i));
			}
		}

		public boolean isIdentity() {
			return this.identity;
		}

		public boolean isRoot() {
			return parentTableRelation == null;
		}

		public List<Column> getColumns() {
			return columns;
		}

		public List<Column> getRelatedColumns() {
			return relatedColumns;
		}

		public ForeignKeyConstraint getForeignKeyConstraint() {
			return foreignKeyConstraint;
		}

		public Table getParent() {
			if (foreignKeyConstraint != null) {
				return foreignKeyConstraint.getRelatedTable();
			}
			return null;
		}

		public Map<SqlType, StatementHolder> getStatementHolders() {
			return statementHolders;
		}

		public SqlSignature getSqlSignature() {
			return this.sqlSignature;
		}

		public SqlSignature getOrCreateSqlSignature(List<Row> rows) {
			if (this.sqlSignature == null) {
				this.sqlSignature = new SqlSignature(table, rows);
				return this.sqlSignature;
			}
			this.sqlSignature.reCalculate(rows);
			return this.sqlSignature;
		}

		public SqlSignature createSqlSignature(List<Row> rows) {
			if (this.sqlSignature == null) {
				this.sqlSignature = new SqlSignature(table, rows);
			}
			return this.sqlSignature;
		}

		public void addChild(TableRelation child) {
			child.setParentTableRelation(this);
			this.children.add(child);
		}

		public List<TableRelation> getChildren() {
			return children;
		}

		@Override
		public int hashCode() {
			return Objects.hash(table.getSchemaName(), table.getName());
		}

		public void addJoin(String alias, String parentAlias, AbstractSqlBuilder<?> builder) {
			TableRelation parent = this.getParentTableRelation();
			builder.lineBreak();
			builder.inner().join().nameAs(parent.getTable(), parentAlias);
			builder.lineBreak();
			builder.on().brackets(() -> {
				this.forEach((j, c, rc) -> {
					builder.and(j > 0);
					builder.name(alias + ".", c);
					builder.eq();
					builder.name(parentAlias + ".", rc);
				});
			});
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) {
				return true;
			}
			if (!(obj instanceof TableRelation)) {
				return false;
			}
			TableRelation cst = (TableRelation) obj;
			if (!Objects.equals(this.table, cst.table)) {
				return false;
			}
			return true;
		}

		public Row newRow() {
			final Row row = table.newRow();
			this.rows.add(row);
			if (parentTableRelation != null) {
				row.setParentRow(parentTableRelation.getRow());
			}
			if (table.getDialect().getCorrelationStrategy().isReturnSourceRowid()) {
				// for SQL Server
				SchemaUtils.setInternalRowId(row, (int) batchCount);
			}
			batchCount++;
			this.row = row;
			return row;
		}

		public List<Row> getRows() {
			return this.rows;
		}

		protected Row getRow() {
			return row;
		}

		protected void setRow(Row row) {
			this.row = row;
		}

		private Row row;

		@Override
		public String toString() {
			ToStringBuilder builder = new ToStringBuilder();
			builder.add("table", table.getName());
			builder.addColumnNames("columns", getColumns());
			if (getParent() != null) {
				builder.add("parent", getParent().getName());
				builder.addColumnNames("relatedColumns", getRelatedColumns());
			}
			SeparatedStringBuilder sep = new SeparatedStringBuilder(",");
			sep.setStart("(").setEnd(")");
			for (TableRelation tableRelation : children) {
				sep.add(tableRelation.getTable().getName());
			}
			builder.add("children", sep.toString());
			return builder.toString();
		}

		public void setRowOperation(Row row, RowOperation rowOperation) {
			row.setRowOperation(rowOperation);
		}

		@Override
		public void close() {
			for (StatementHolder holder : this.statementHolders.values()) {
				holder.close();
			}
			statementHolders.clear();
			resetBatchCount();
			if (nextHandler != null) {
				nextHandler.close();
				nextHandler = null;
			}
			this.selectRegistered = false;
			FileUtils.close(selectStatement);
			this.rows.clear();
			this.sqlSignature = null;
			this.row = null;
		}
	}

	@Override
	public Iterator<TableRelation> iterator() {
		return qualifiedTableMap.values().iterator();
	}
}
