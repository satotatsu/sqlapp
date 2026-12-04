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

import java.sql.SQLException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.node.SqlNode;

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

	private static final Pattern PARTITION_COLUMN_DEF = Pattern.compile("\\s*[^(]+\\((?<column>.*)\\)\\s*",
			Pattern.CASE_INSENSITIVE);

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
			Matcher matcher = PARTITION_COLUMN_DEF.matcher(partitionStrategyColumn);
			matcher.matches();
			String column = matcher.group("column");
			table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn(column));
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
