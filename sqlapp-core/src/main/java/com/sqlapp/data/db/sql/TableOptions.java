/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package com.sqlapp.data.db.sql;

import java.io.Serializable;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.function.ColumnFunction;
import com.sqlapp.data.schemas.function.ColumnPredicate;
import com.sqlapp.data.schemas.function.ColumnStringFunction;
import com.sqlapp.data.schemas.function.RowColumnStringFunction;
import com.sqlapp.data.schemas.function.SQLExceptionSupplier;
import com.sqlapp.data.schemas.function.SerializableFunction;
import com.sqlapp.data.schemas.function.SerializablePredicate;
import com.sqlapp.data.schemas.function.StringPredicate;
import com.sqlapp.data.schemas.function.StringSupplier;
import com.sqlapp.data.schemas.function.TableBiPredicate;
import com.sqlapp.data.schemas.function.TableFunction;
import com.sqlapp.data.schemas.function.TableIntegerFunction;
import com.sqlapp.data.schemas.function.TablePredicate;
import com.sqlapp.data.schemas.function.TableSqlBuilder;
import com.sqlapp.data.schemas.function.TableStringFunction;
import com.sqlapp.util.AbstractSqlBuilder;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * テーブルオプション
 * 
 * @author tatsuo satoh
 * 
 */
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
public class TableOptions extends AbstractBean implements Serializable {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 7979457626849940402L;
	/**
	 * Foreign Key Constraintを出力するか?
	 */
	private TablePredicate withForeignKeyConstraint = (table -> true);

	public void setWithForeignKeyConstraint(final TablePredicate withForeignKeyConstraint) {
		this.withForeignKeyConstraint = withForeignKeyConstraint;
	}

	public void setWithForeignKeyConstraint(final boolean bool) {
		this.withForeignKeyConstraint = (table -> bool);
	}

	/**
	 * Unique Constraintを出力するか?
	 */
	private TablePredicate withUniqueConstraint = (table -> true);

	/**
	 * オンラインインデックス
	 */
	private TableBiPredicate<Index> onlineIndex = (table, index) -> false;

	public void setOnlineIndex(TableBiPredicate<Index> onlineIndex) {
		this.onlineIndex = onlineIndex;
	}

	public void setOnlineIndex(final boolean bool) {
		this.onlineIndex = (table, index) -> bool;
	}

	public void setWithUniqueConstraint(final boolean bool) {
		this.withUniqueConstraint = (table -> bool);
	}

	public void setWithUniqueConstraint(final TablePredicate withUniqueConstraint) {
		this.withUniqueConstraint = withUniqueConstraint;
	}

	/**
	 * Check Constraintを出力するか?
	 */
	private TablePredicate withCheckConstraint = (table -> true);

	public void setWithCheckConstraint(final boolean bool) {
		this.withCheckConstraint = (table -> bool);
	}

	public void setWithCheckConstraint(final TablePredicate withCheckConstraint) {
		this.withCheckConstraint = withCheckConstraint;
	}

	/**
	 * Exclude Constraintを出力するか?
	 */
	private TablePredicate withExcludeConstraint = (table -> true);

	public void setWithExcludeConstraint(final boolean bool) {
		this.withExcludeConstraint = (table -> bool);
	}

	public void setWithExcludeConstraint(final TablePredicate withExcludeConstraint) {
		this.withExcludeConstraint = withExcludeConstraint;
	}

	/**
	 * DROP PARTITIONを出力するか?
	 */
	private TablePredicate allowDropPartition = (table -> true);

	public void setAllowDropPartition(final boolean bool) {
		this.allowDropPartition = (table -> bool);
	}

	public void setAllowDropPartition(final TablePredicate allowDropPartition) {
		this.allowDropPartition = allowDropPartition;
	}

	/**
	 * ADD PARTITIONを出力するか?
	 */
	private TablePredicate allowAddPartition = (table -> true);

	public void setAllowAddPartition(final boolean bool) {
		this.allowAddPartition = (table -> bool);
	}

	public void setAllowAddPartition(final TablePredicate allowAddPartition) {
		this.allowAddPartition = allowAddPartition;
	}

	/**
	 * DML COMMIT PER TABLE
	 */
	private TablePredicate commitPerTable = (table -> false);

	/**
	 * ON COMMIT PRESERVE ROWS
	 */
	private TablePredicate tempTableOnCommitPreserveRows = (t) -> true;

	public void setTempTableOnCommitPreserveRows(final boolean bool) {
		this.tempTableOnCommitPreserveRows = (table -> bool);
	}

	public void setTempTableOnCommitPreserveRows(final TablePredicate tempTableOnCommitPreserveRows) {
		this.tempTableOnCommitPreserveRows = tempTableOnCommitPreserveRows;
	}

	private static final ColumnStringFunction originalParameterExpression = (column, def) -> {
		if (def == null) {
			return "/*" + column.getName() + "*/1";
		} else {
			if (def.contains("(")) {
				return "/*" + column.getName() + "*/''";
			}
			return "/*" + column.getName() + "*/" + def;
		}
	};

	private ColumnStringFunction parameterExpression = originalParameterExpression;

	private SerializableFunction<String, String> ifStartExpression = (condition) -> {
		return ("/*if " + condition + " */");
	};

	private SerializableFunction<String, String> isNotEmptyExpression = (condition) -> {
		return ("isNotEmpty(" + condition + ")");
	};

	private StringSupplier endIfExpression = () -> "/*end*/";

	public void setParameterExpression(final ColumnStringFunction parameterExpression) {
		this.parameterExpression = parameterExpression;
	}

	public void setEndIfExpression(final StringSupplier endIfExpression) {
		this.endIfExpression = endIfExpression;
	}

	public void setEndIfExpression(final String expression) {
		this.endIfExpression = () -> expression;
	}

	public void setCommitPerTable(final TablePredicate commitPerTable) {
		this.commitPerTable = commitPerTable;
	}

	public void setCommitPerTable(final boolean bool) {
		this.commitPerTable = (table -> bool);
	}

	/** Sets the commit policy for all tables using the existing setter. */
	public void commitPerTable(final boolean value) {
		setCommitPerTable(value);
	}

	/** Sets a per-table commit policy. */
	public void commitPerTable(final TablePredicate predicate) {
		setCommitPerTable(predicate);
	}

	private SerializablePredicate<SqlType> commitPerSqlType = (sqlType) -> false;

	public void setCommitPerSqlType(final SerializablePredicate<SqlType> commitPerSqlType) {
		this.commitPerSqlType = commitPerSqlType;
	}

	public void setCommitPerSqlType(final boolean bool) {
		this.commitPerSqlType = (sqlType) -> bool;
	}

	/**
	 * MERGE ALL時にDELETEをするか?
	 */
	private TablePredicate mergeTableWithDelete = (table -> false);

	public void setMergeTableWithDelete(final TablePredicate mergeTableWithDelete) {
		this.mergeTableWithDelete = mergeTableWithDelete;
	}

	public void setMergeTableWithDelete(final boolean bool) {
		mergeTableWithDelete = (table -> bool);
	}

	/**
	 * MERGE TABLEにRETURNING句を付けるか?
	 */
	private TablePredicate mergeTableWithReturning = (table -> false);

	public void setMergeTableWithReturning(final boolean bool) {
		mergeTableWithReturning = (table -> bool);
	}

	/**
	 * RETURNING句での旧行の別名。
	 */
	private TableStringFunction returningOldAlias = (table -> null);

	public void setReturningOldAlias(final String value) {
		returningOldAlias = (table -> value);
	}

	/**
	 * RETURNING句での新行の別名。
	 */
	private TableStringFunction returningNewAlias = (table -> null);

	public void setReturningNewAlias(final String value) {
		returningNewAlias = (table -> value);
	}

	/**
	 * MERGE ROWS時にDELETEをするか?
	 */
	private TablePredicate mergeRowsWithDelete = (table -> false);

	public void setMergeRowsWithDelete(final TablePredicate mergeRowsWithDelete) {
		this.mergeRowsWithDelete = mergeRowsWithDelete;
	}

	public void setMergeRowsWithDelete(final boolean bool) {
		mergeRowsWithDelete = (table -> bool);
	}

	private static int DEFAULT_DML_BATCH_SIZE = 500;
	/**
	 * Batch Size for INSERT or UPDATE OR DELETE OR MERGE
	 */
	private TableIntegerFunction dmlBatchSize = (t -> DEFAULT_DML_BATCH_SIZE);

	public void setDmlBatchSize(final TableIntegerFunction dmlBatchSize) {
		this.dmlBatchSize = dmlBatchSize;
	}

	public void setDmlBatchSize(final int value) {
		this.dmlBatchSize = (table -> value);
	}

	/** Sets the DML batch size for all tables. */
	public void dmlBatchSize(final int value) {
		setDmlBatchSize(value);
	}

	/** Sets a per-table DML batch size. */
	public void dmlBatchSize(final TableIntegerFunction function) {
		setDmlBatchSize(function);
	}

	/**
	 * Created At column Predicate
	 */
	private ColumnPredicate createdAtColumn = (c -> c.getDataType().isDateTime()
			&& c.getName().equalsIgnoreCase("created_at"));

	public void setCreatedAtColumn(final ColumnPredicate createdAtColumn) {
		this.createdAtColumn = createdAtColumn;
	}

	public void setCreatedAtColumn(final String columnName) {
		this.createdAtColumn = (c -> c.getDataType().isDateTime() && c.getName().equalsIgnoreCase(columnName));
	}

	/**
	 * Updated At column Predicate
	 */
	private ColumnPredicate updatedAtColumn = (c -> c.getDataType().isDateTime()
			&& c.getName().equalsIgnoreCase("updated_at"));

	public void setUpdatedAtColumn(final ColumnPredicate updatedAtColumn) {
		this.updatedAtColumn = updatedAtColumn;
	}

	public void setUpdatedAtColumn(final String columnName) {
		this.updatedAtColumn = (c -> c.getDataType().isDateTime() && c.getName().equalsIgnoreCase(columnName));
	}

	/**
	 * Optimistic Lock column Predicate
	 */
	private ColumnPredicate optimisticLockColumn = (c -> c.getName().equalsIgnoreCase("lock_version")
			|| c.getName().equalsIgnoreCase("version_no"));

	public void setOptimisticLockColumn(final ColumnPredicate optimisticLockColumn) {
		this.optimisticLockColumn = optimisticLockColumn;
	}

	public void setOptimisticLockColumn(final String columnName) {
		this.optimisticLockColumn = (c -> c.getName().equalsIgnoreCase(columnName));
	}

	/** Selects the optimistic-lock column by name, ignoring case. */
	public void optimisticLockColumn(final String columnName) {
		setOptimisticLockColumn(columnName);
	}

	/** Selects optimistic-lock columns with a predicate. */
	public void optimisticLockColumn(final ColumnPredicate predicate) {
		setOptimisticLockColumn(predicate);
	}

	/**
	 * Insertable column Predicate
	 */
	private ColumnPredicate insertableColumn = (c -> true);

	public void setInsertableColumn(final ColumnPredicate insertableColumn) {
		this.insertableColumn = insertableColumn;
	}

	public void setInsertableColumn(final boolean bool) {
		this.insertableColumn = (c -> bool);
	}

	/**
	 * Updateable column Predicate
	 */
	private ColumnPredicate updateableColumn = (c -> true);

	public void setUpdateableColumn(final ColumnPredicate updateableColumn) {
		this.updateableColumn = updateableColumn;
	}

	public void setUpdateableColumn(final boolean bool) {
		this.updateableColumn = (c -> bool);
	}

	/**
	 * Function for insert table column.
	 */
	private ColumnFunction<String> insertTableColumnValue = (c) -> c.getName();
	/**
	 * Function for update table column.
	 */
	private ColumnFunction<String> updateTableColumnValue = (c) -> c.getName();
	/**
	 * Function for insert row value.
	 */
	private RowColumnStringFunction insertRowSqlValue = (r, c, v) -> v;
	/**
	 * ${readFileAsBytes('src/main/resources/path')}
	 */
	private StringPredicate dynamicValue = (v) -> v != null && v.startsWith("${") && v.endsWith("}");
	/**
	 * Function for insert row value.
	 */
	private RowColumnStringFunction updateRowSqlValue = (r, c, v) -> v;
	/**
	 * Optimistic Lock column insert COALESCE( column, 0 )
	 */
	private ColumnPredicate withCoalesceAtInsert = (c -> false);

	public void setWithCoalesceAtInsert(final boolean bool) {
		this.withCoalesceAtInsert = (c -> bool);
	}

	public void setWithCoalesceAtInsert(final ColumnPredicate withCoalesceAtInsert) {
		this.withCoalesceAtInsert = withCoalesceAtInsert;
	}

	/** temp table name */
	private TableStringFunction tempTableName = (t -> t.getName() + "_temp");

	/** column remarks */
	private ColumnPredicate withColumnRemarks = (c -> false);

	public void setWithColumnRemarks(final boolean bool) {
		this.withColumnRemarks = (c -> bool);
	}

	public void setWithColumnRemarks(final ColumnPredicate withColumnRemarks) {
		this.withColumnRemarks = withColumnRemarks;
	}

	private TablePredicate selectAllColumnAsAsterisk = t -> true;

	public void setSelectAllColumnAsAsterisk(final boolean bool) {
		this.selectAllColumnAsAsterisk = (t -> bool);
	}

	public void setSelectAllColumnAsAsterisk(final TablePredicate selectAllColumnAsAsterisk) {
		this.selectAllColumnAsAsterisk = selectAllColumnAsAsterisk;
	}

	/**
	 * Optimistic Lock column update COALESCE( column, 0 )
	 */
	private ColumnPredicate withCoalesceAtUpdate = (c -> false);

	public ColumnPredicate getWithCoalesceAtUpdate() {
		return this.withCoalesceAtUpdate;
	}

	public void setWithCoalesceAtUpdate(final boolean bool) {
		this.withCoalesceAtUpdate = (c -> bool);
	}

	public void setWithCoalesceAtUpdate(final ColumnPredicate withCoalesceAtUpdate) {
		this.withCoalesceAtUpdate = withCoalesceAtUpdate;
	}

	public void setTempTableName(final TableStringFunction tempTableName) {
		this.tempTableName = tempTableName;
	}

	/**
	 * Auto Increment column Predicate
	 */
	private ColumnPredicate autoIncrementColumn = (c -> c.isIdentity() || c.getDataType().isAutoIncrementable());
	/**
	 * SELECT ALLのWHERE以降の条件
	 */
	private TableSqlBuilder<AbstractSqlBuilder<?>> selectAllCondition = null;

	public void setSelectAllCondition(final TableSqlBuilder<AbstractSqlBuilder<?>> selectAllCondition) {
		this.selectAllCondition = selectAllCondition;
	}

	/**
	 * UPDATE ALLのWHERE以降の条件
	 */
	private TableSqlBuilder<AbstractSqlBuilder<?>> updateAllCondition = null;

	public void setUpdateAllCondition(final TableSqlBuilder<AbstractSqlBuilder<?>> updateAllCondition) {
		this.updateAllCondition = updateAllCondition;
	}

	/**
	 * UPDATE ALLのWHERE以降の条件
	 */
	private TableSqlBuilder<AbstractSqlBuilder<?>> deleteAllCondition = null;

	public void setDeleteAllCondition(final TableSqlBuilder<AbstractSqlBuilder<?>> deleteAllCondition) {
		this.deleteAllCondition = deleteAllCondition;
	}

	public void setTruncateSqlType(final SqlType sqlType) {
		this.truncateSqlType = t -> sqlType;
	}

	public void setTruncateSqlType(final Function<Table, SqlType> truncateSqlType) {
		this.truncateSqlType = truncateSqlType;
	}

	/**
	 * INSERT SQL TYPE
	 */
	private SqlType insertSqlType = SqlType.INSERT;
	/**
	 * UPDATE SQL TYPE
	 */
	private SqlType updateSqlType = SqlType.UPDATE;
	/**
	 * DELETE SQL TYPE
	 */
	private SqlType deleteSqlType = SqlType.DELETE;
	/**
	 * TRUNCATE SQL TYPE
	 */
	private Function<Table, SqlType> truncateSqlType = t -> SqlType.TRUNCATE;
	/**
	 * TABLE LOCK MODE
	 */
	private Function<Table, TableLockMode> lockMode = t -> TableLockMode.EXCLUSIVE;
	/**
	 * DDL column comment
	 */
	private ColumnFunction<String> columnComment = (c) -> c.getRemarks();
	/**
	 * SELECT column comment
	 */
	private ColumnFunction<String> selectColumnComment = (c) -> null;
	/**
	 * INSERT column comment
	 */
	private ColumnFunction<String> insertColumnComment = (c) -> null;
	/**
	 * UPDATE column comment
	 */
	private ColumnFunction<String> updateColumnComment = (c) -> null;
	/**
	 * WHERE column comment
	 */
	private ColumnFunction<String> whereColumnComment = (c) -> null;
	/**
	 * table comment
	 */
	private TableFunction<String> tableComment = (t) -> null;
	/**
	 * Temporary table name prefix
	 */
	private TableFunction<String> temporaryTableNamePrefix = (t) -> null;
	/**
	 * Temporary table name suffix
	 */
	private TableFunction<String> temporaryTableNameSuffix = (t) -> null;
	/**
	 * Parent Table
	 */
	private TableFunction<Table> parentTable = (t) -> null;
	/**
	 * UPDATE KEY MATCHING COLUMN Strategy
	 */
	private TableFunction<ColumnSelectionStrategy> updateKeyColumnsMatchingStrategy = (
			t) -> ColumnSelectionStrategy.PRIMARY_KEY_OR_UNIQUE_KEY_OR_NOT_NULL_UNIQUE_INDEX;
	/**
	 * INSERT SELECT NOT EXISTS COLUMN Strategy
	 */
	private TableFunction<ColumnSelectionStrategy> insertSelectNotExistsKeyColumnsMatchingStrategy = (
			t) -> ColumnSelectionStrategy.UNIQUE_KEY_OR_NOT_NULL_UNIQUE_INDEX_OR_PRIMARY_KEY;
	/**
	 * MERGE KEY MATCHING COLUMN Strategy
	 */
	private TableFunction<ColumnSelectionStrategy> mergeKeyColumnsMatchingStrategy = (
			t) -> ColumnSelectionStrategy.UNIQUE_KEY_OR_NOT_NULL_UNIQUE_INDEX_OR_PRIMARY_KEY;
	/**
	 * DELETE KEY MATCHING COLUMN Strategy
	 */
	private TableFunction<ColumnSelectionStrategy> deleteKeyColumnsMatchingStrategy = (
			t) -> ColumnSelectionStrategy.PRIMARY_KEY_OR_UNIQUE_KEY_OR_NOT_NULL_UNIQUE_INDEX;
	/**
	 * LOAD DATA MATCHING COLUMN Strategy
	 */
	private TableFunction<ColumnSelectionStrategy> loadDataKeyColumnsMatchingStrategy = updateKeyColumnsMatchingStrategy;
	/**
	 * SELECT ORDER BY COLUMN Strategy
	 */
	private TableFunction<ColumnSelectionStrategy> selectOrderByColumnsStrategy = (
			t) -> ColumnSelectionStrategy.UNIQUE_KEY_OR_PRIMARY_KEY_OR_NOT_NULL_UNIQUE_INDEX;
	/**
	 * INSERT ROWS or MERGE ROWS RETURNING COLUMN Strategy
	 */
	private TableFunction<ColumnSelectionStrategy> returningColumnStrategy = (t) -> ColumnSelectionStrategy.PRIMARY_KEY;

	private TableFunction<List<Row>> tableRowsStrategy = (t) -> t.getRows();

	private TableFunction<RowComparisonOperator> selectByRowComparisonOperatorStrategy = (
			t) -> RowComparisonOperator.EQUAL;

	public <T> T useSelectByRowComparisonOperatorStrategy(
			TableFunction<RowComparisonOperator> selectByRowComparisonOperatorStrategy, Supplier<T> supplier) {
		TableFunction<RowComparisonOperator> current = this.selectByRowComparisonOperatorStrategy;
		this.selectByRowComparisonOperatorStrategy = selectByRowComparisonOperatorStrategy;
		T ret = supplier.get();
		this.selectByRowComparisonOperatorStrategy = current;
		return ret;
	}

	public <T> T useTableRowStrategy(TableFunction<List<Row>> tableRowsStrategy, SQLExceptionSupplier<T> supplier)
			throws SQLException {
		TableFunction<List<Row>> current = this.tableRowsStrategy;
		this.tableRowsStrategy = tableRowsStrategy;
		T ret = supplier.get();
		this.tableRowsStrategy = current;
		return ret;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#clone()
	 */
	@Override
	public TableOptions clone() {
		return (TableOptions) super.clone();
	}

}
