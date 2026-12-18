/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.postgres.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionKeyParser;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Constraint;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.CommonUtils;

/**
 * Postgres10.0 Table Reader
 * 
 * @author satoh
 *
 */
public class Postgres100TableReader extends Postgres93TableReader {

	protected Postgres100TableReader(Dialect dialect) {
		super(dialect);
		this.setRelkind("r", "p");
	}

	private static final Pattern LIST_PARTITION_DEF = Pattern
			.compile("\\s*FOR\\s+VALUES\\s+IN\\s*\\((?<highValue>.*?)\\)\\s*", Pattern.CASE_INSENSITIVE);

	private static final Pattern RANGE_PARTITION_DEF = Pattern.compile(
			"\\s*FOR\\s+VALUES\\s+FROM\\s*\\((?<lowValue>.*?)\\)\\s+TO\\s*\\((?<highValue>.*?)\\)\\s*",
			Pattern.CASE_INSENSITIVE);

	/**
	 * Specific key for a partition bound that is not stored in the low and high
	 * values, such as {@code DEFAULT} or a HASH bound.
	 */
	public static final String PARTITION_BOUND_SPECIFIC = "postgres.partitionBound";

	/**
	 * Specific key, set to {@code true} on a column, constraint or index of a
	 * partition that comes from the partition parent ({@code attinhcount},
	 * {@code coninhcount}/{@code conparentid}, or an index that is a partition of a
	 * parent index). PostgreSQL creates these with {@code PARTITION OF}, so they
	 * are not written again.
	 */
	public static final String INHERITED_SPECIFIC = "postgres.inherited";

	/**
	 * Specific key, set to {@code true} on an inherited column of a partition that
	 * is NOT NULL while the parent column is not.
	 */
	public static final String PARTITION_LOCAL_NOT_NULL_SPECIFIC = "postgres.partitionLocalNotNull";

	/**
	 * Specific key, set to {@code true} on an inherited column of a partition whose
	 * default differs from the default of the parent column.
	 */
	public static final String PARTITION_LOCAL_DEFAULT_SPECIFIC = "postgres.partitionLocalDefault";

	@Override
	protected Table createTable(ExResultSet rs) throws SQLException {
		Table table = super.createTable(rs);
		setSpecifics(rs, "fillfactor", table);
		setSpecifics(rs, "autovacuum_enabled", table);
		setSpecifics(rs, "autovacuum_vacuum_threshold", table);
		setSpecifics(rs, "autovacuum_vacuum_scale_factor", table);
		setSpecifics(rs, "autovacuum_vacuum_cost_delay", table);
		setSpecifics(rs, "autovacuum_vacuum_cost_limit", table);
		setSpecifics(rs, "autovacuum_freeze_min_age", table);
		setSpecifics(rs, "autovacuum_freeze_max_age", table);
		setSpecifics(rs, "autovacuum_freeze_table_age", table);
		setSpecifics(rs, "autovacuum_multixact_freeze_min_age", table);
		setSpecifics(rs, "autovacuum_multixact_freeze_max_age", table);
		setSpecifics(rs, "autovacuum_multixact_freeze_table_age", table);
		setSpecifics(rs, "autovacuum_analyze_threshold", table);
		setSpecifics(rs, "autovacuum_analyze_scale_factor", table);
		String partStrategy = getString(rs, "partition_strategy");
		String partitionExpression = getString(rs, "partition_expression");
		String partitionStrategyColumn = getString(rs, "partition_strategy_column");
		if (partStrategy != null) {
			table.getSpecifics().put("postgres.partitionBy", partitionStrategyColumn);
			table.toPartitioning();
			table.getPartitioning().setPartitioningType(partStrategy);
			// columns and expressions in key order
			for (PostgresPartitionKeyParser.Element element : PostgresPartitionKeyParser
					.parse(partitionStrategyColumn)) {
				if (element.isColumn()) {
					table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn(element.columnName()));
				} else {
					table.getPartitioning().getPartitioningColumns().addExpression(element.text());
				}
			}
		}
		if (partitionExpression != null) {
			Table parentTable = new Table(getString(rs, "parent_table_name"));
			parentTable.setSchemaName(getString(rs, "parent_schema_name"));
			setPartitionBound(table, parentTable, partitionExpression);
		}
		return table;
	}

	/**
	 * Sets the partition parent and bound of a partition read from
	 * {@code pg_get_expr(relpartbound)}.
	 * <p>
	 * RANGE and LIST bounds are stored in the low and high values. Other bounds,
	 * such as {@code DEFAULT} and HASH {@code FOR VALUES WITH (...)} (both
	 * PostgreSQL 11 or later), keep the parent link with no low or high value, and
	 * the original bound expression is kept in the
	 * {@value #PARTITION_BOUND_SPECIFIC} specific.
	 * </p>
	 */
	protected void setPartitionBound(Table table, Table parentTable, String partitionExpression) {
		Matcher matcher = RANGE_PARTITION_DEF.matcher(partitionExpression);
		if (matcher.matches()) {
			table.setPartitionParent(parentTable, matcher.group("lowValue"), matcher.group("highValue"));
			return;
		}
		matcher = LIST_PARTITION_DEF.matcher(partitionExpression);
		if (matcher.matches()) {
			table.setPartitionParent(parentTable, null, matcher.group("highValue"));
			return;
		}
		table.setPartitionParent(parentTable, null, null);
		table.getSpecifics().put(PARTITION_BOUND_SPECIFIC, partitionExpression.trim());
	}

	/**
	 * Reads with fixed {@code DateStyle} and {@code TimeZone}, so that partition
	 * bounds from {@code pg_get_expr} do not depend on the connection settings.
	 */
	@Override
	protected List<Table> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo productVersionInfo) {
		return PostgresMetadataSession.with(connection, PostgresMetadataSession.EXPRESSION_SETTINGS,
				() -> super.doGetAll(connection, context, productVersionInfo));
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Table> list)
			throws SQLException {
		super.setMetadataDetail(connection, context, list);
		setPartitionInheritance(connection, context, list);
	}

	/**
	 * Marks the columns, constraints and indexes that partitions inherit from their
	 * parent, with one query for all partitions read.
	 */
	protected void setPartitionInheritance(Connection connection, ParametersContext context, List<Table> list) {
		if (CommonUtils.isEmpty(list)) {
			return;
		}
		final Map<String, Table> partitions = new java.util.LinkedHashMap<>();
		for (Table table : list) {
			if (table.getPartitionParent() != null) {
				partitions.put(partitionKey(table.getSchemaName(), table.getName()), table);
			}
		}
		if (partitions.isEmpty()) {
			return;
		}
		ParametersContext clone = context.clone();
		clone.put(SCHEMA_NAME,
				CommonUtils.linkedSet(partitions.values().stream().map(Table::getSchemaName).toArray(String[]::new)));
		clone.put(TABLE_NAME,
				CommonUtils.linkedSet(partitions.values().stream().map(Table::getName).toArray(String[]::new)));
		execute(connection, getPartitionInheritanceSqlNode(), clone, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				setInherited(partitions, rs);
			}
		});
	}

	/**
	 * Marks one row of the inheritance query.
	 *
	 * @param partitions partitions by {@link #partitionKey(String, String)}
	 * @param rs         row of {@code partitionInheritance*.sql}
	 */
	protected void setInherited(Map<String, Table> partitions, ExResultSet rs) throws SQLException {
		Table table = partitions.get(partitionKey(getString(rs, SCHEMA_NAME), getString(rs, TABLE_NAME)));
		if (table == null) {
			return;
		}
		setInherited(table, getString(rs, "object_type"), getString(rs, "object_name"), getInt(rs, "inherit_count") > 0,
				Boolean.TRUE.equals(getBoolean(rs, "local_not_null")),
				Boolean.TRUE.equals(getBoolean(rs, "local_default")));
	}

	static void setInherited(Table table, String objectType, String objectName, boolean inherited, boolean localNotNull,
			boolean localDefault) {
		if ("COLUMN".equals(objectType)) {
			Column column = table.getColumns().get(objectName);
			if (column == null) {
				return;
			}
			if (inherited) {
				column.getSpecifics().put(INHERITED_SPECIFIC, "true");
			}
			if (localNotNull) {
				column.getSpecifics().put(PARTITION_LOCAL_NOT_NULL_SPECIFIC, "true");
			}
			if (localDefault) {
				column.getSpecifics().put(PARTITION_LOCAL_DEFAULT_SPECIFIC, "true");
			}
		} else if ("CONSTRAINT".equals(objectType)) {
			if (!inherited) {
				return;
			}
			Constraint constraint = table.getConstraints().get(objectName);
			if (constraint != null) {
				constraint.getSpecifics().put(INHERITED_SPECIFIC, "true");
			}
			for (Column column : table.getColumns()) {
				if (column.getCheckConstraint() != null && objectName.equals(column.getCheckConstraint().getName())) {
					column.getCheckConstraint().getSpecifics().put(INHERITED_SPECIFIC, "true");
				}
			}
		} else if ("INDEX".equals(objectType)) {
			Index index = table.getIndexes().get(objectName);
			if (index != null && inherited) {
				index.getSpecifics().put(INHERITED_SPECIFIC, "true");
			}
		}
	}

	static String partitionKey(String schemaName, String tableName) {
		return schemaName + '\0' + tableName;
	}

	/**
	 * @return the query of inherited columns and constraints. Before PostgreSQL 11
	 *         a partitioned table has no indexes and its partitions have no
	 *         constraint parents.
	 */
	protected SqlNode getPartitionInheritanceSqlNode() {
		return getSqlNodeCache().getString("partitionInheritance100.sql");
	}

	@Override
	protected void addInherits(Table table, Table pTable) {
		if (table.getPartitionParent() == null) {
			table.getInherits().add(pTable);
		}
	}

	@Override
	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("tables100.sql");
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new Postgres100ColumnReader(this.getDialect());
	}
}
