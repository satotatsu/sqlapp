/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.UniqueConstraintReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Order;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.jdbc.ExResultSet;

/**
 * HiRDB primary keys have no user-specified constraint name; retain the backing
 * index name.
 */
public class HiRDBPrimaryKeyReader extends UniqueConstraintReader {
	/**
	 * Creates this HiRDB component.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBPrimaryKeyReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<UniqueConstraint> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		Map<List<String>, UniqueConstraint> result = new LinkedHashMap<>();
		var columnCounts = new java.util.IdentityHashMap<UniqueConstraint, Integer>();
		var divided = new java.util.HashSet<UniqueConstraint>();
		execute(connection, getSqlNodeCache().getString("indexes.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				if (!"Y".equals(getString(rs, "PRIMARY_KEY")))
					return;
				String schema = getString(rs, "TABLE_SCHEMA"), table = getString(rs, "TABLE_NAME"),
						name = getString(rs, "INDEX_NAME");
				UniqueConstraint key = result.computeIfAbsent(List.of(schema, table, name), identity -> {
					UniqueConstraint value = new UniqueConstraint(name);
					value.setPrimaryKey(true);
					value.setSchemaName(schema);
					value.setTableName(table);
					return value;
				});
				int columnCount = HiRDBIndexColumnSupport.validate(rs, key.getColumns());
				Integer previousCount = columnCounts.putIfAbsent(key, columnCount);
				if (previousCount != null && previousCount != columnCount)
					throw new SQLException("Inconsistent HiRDB index column count: " + key.getName());
				if ("Y".equals(getString(rs, "CLUSTER_KEY")))
					key.setIndexType(IndexType.Clustered);
				String area = getString(rs, "RDAREA_NAME");
				if (area == null && getString(rs, "DCOLUMN_NAME") != null)
					divided.add(key);
				Object free = rs.getObject("FREE_AREA");
				if (free != null)
					key.getSpecifics().put("hirdb.FREE_AREA", free.toString());
				String split = getString(rs, "SPLIT_OPT");
				if (split != null)
					key.getSpecifics().put("hirdb.SPLIT_OPT", split);
				if (area != null)
					key.getSpecifics().put("hirdb.RDAREA_NAME", area);
				key.getColumns().add(new ReferenceColumn(getString(rs, "COLUMN_NAME"))
						.setOrder("D".equals(getString(rs, "ASC_DESC")) ? Order.Desc : Order.Asc));
			}
		});
		if (!divided.isEmpty())
			execute(connection, getSqlNodeCache().getString("index-partitions.sql"), context,
					new HiRDBResultSetNextHandler() {
						@Override
						public void handleResultSetNext(ExResultSet rs) throws SQLException {
							var key = result.get(List.of(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME"),
									getString(rs, "INDEX_NAME")));
							if (key == null || !divided.contains(key))
								return;
							long count = key.getSpecifics().keySet().stream()
									.filter(k -> k.startsWith("hirdb.RDAREA_PARTITION.")).count();
							int ordinal = rs.getInt("DIV_NO");
							if (ordinal != count + 1 || getString(rs, "RDAREA_NAME") == null)
								throw new SQLException("Incomplete HiRDB primary-key partition placement");
							key.getSpecifics().put("hirdb.RDAREA_PARTITION." + ordinal, getString(rs, "RDAREA_NAME"));
						}
					});
		for (var key : divided)
			if (!key.getSpecifics().containsKey("hirdb.RDAREA_PARTITION.2"))
				throw new IllegalStateException("Missing HiRDB primary-key partitions");
		for (var entry : columnCounts.entrySet())
			if (entry.getKey().getColumns().size() != entry.getValue())
				throw new IllegalStateException("Incomplete HiRDB index columns: " + entry.getKey().getName());
		return new ArrayList<>(result.values());
	}
}
