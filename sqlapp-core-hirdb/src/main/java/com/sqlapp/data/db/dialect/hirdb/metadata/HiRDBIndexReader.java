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
import com.sqlapp.data.db.metadata.IndexReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Order;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.jdbc.ExResultSet;

/** Joins SQL_INDEXES and SQL_INDEX_COLINF once for the entire requested set. */
public class HiRDBIndexReader extends IndexReader {
	/**
	 * Creates this HiRDB component.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBIndexReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Index> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		Map<List<String>, Index> result = new LinkedHashMap<>();
		execute(connection, getSqlNodeCache().getString("indexes.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				if ("Y".equals(getString(rs, "PRIMARY_KEY")))
					return;
				String schema = getString(rs, "TABLE_SCHEMA"), table = getString(rs, "TABLE_NAME"),
						name = getString(rs, "INDEX_NAME");
				Index index = result.computeIfAbsent(List.of(schema, table, name), key -> {
					Index value = new Index(name);
					value.setSchemaName(schema);
					value.setTableName(table);
					return value;
				});
				index.setUnique("U".equals(getString(rs, "UNIQUE_TYPE")));
				index.setTableSpaceName(getString(rs, "RDAREA_NAME"));
				index.setIndexType("Y".equals(getString(rs, "CLUSTER_KEY")) ? IndexType.Clustered : null);
				String pluginType = getString(rs, "INDEX_TYPE_NAME");
				if (pluginType != null) {
					if (!"IXXML".equals(pluginType) || !"MASTER".equals(getString(rs, "INDEX_TYPE_OWNER"))
							|| rs.getInt("N_PARTIAL_STRUCTURE_PATHS") > 0)
						throw new SQLException("Unsupported HiRDB plugin index: " + name + " / " + pluginType);
					index.setIndexType(IndexType.Xml);
					index.getSpecifics().put("hirdb.INDEX_TYPE_OWNER", "MASTER");
					index.getSpecifics().put("hirdb.INDEX_TYPE_NAME", pluginType);
					String options = rs.getString("PLUGIN_DESCRIPTION");
					if (options != null)
						index.getSpecifics().put("hirdb.PLUGIN_DESCRIPTION", options);
				}
				if ("Y".equals(getString(rs, "EXCEPT_VALUES")))
					throw new SQLException("HiRDB plugin or excluded-value index metadata is not implemented: " + name);
				String order = getString(rs, "ASC_DESC");
				if (!"A".equals(order) && !"D".equals(order))
					throw new SQLException("Unknown HiRDB index order: " + order);
				index.getColumns().add(new ReferenceColumn(getString(rs, "COLUMN_NAME"))
						.setOrder("D".equals(order) ? Order.Desc : Order.Asc));
			}
		});
		return new ArrayList<>(result.values());
	}
}
