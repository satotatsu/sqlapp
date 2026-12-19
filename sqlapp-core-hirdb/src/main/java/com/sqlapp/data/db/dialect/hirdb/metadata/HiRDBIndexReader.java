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
		var columnCounts = new java.util.IdentityHashMap<Index, Integer>();
		var partial = new java.util.HashSet<Index>();
		var partitioned = new java.util.HashSet<Index>();
		var shapes = new java.util.IdentityHashMap<Index, int[]>();
		var counts = new java.util.IdentityHashMap<Index, Integer>();
		Map<Index, Integer> excludedColumnCounts = new java.util.IdentityHashMap<>();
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
				int columnCount = HiRDBIndexColumnSupport.validate(rs, index.getColumns());
				Integer previousCount = columnCounts.putIfAbsent(index, columnCount);
				if (previousCount != null && previousCount != columnCount)
					throw new SQLException("Inconsistent HiRDB index column count: " + index.getName());
				if (getString(rs, "DCOLUMN_NAME") != null && getString(rs, "RDAREA_NAME") == null)
					partitioned.add(index);
				index.setUnique("U".equals(getString(rs, "UNIQUE_TYPE")));
				index.setTableSpaceName(getString(rs, "RDAREA_NAME"));
				index.setIndexType("Y".equals(getString(rs, "CLUSTER_KEY")) ? IndexType.Clustered : null);
				if (rs.getInt("N_PARTIAL_STRUCTURE_PATHS") > 0) {
					if (rs.getInt("N_PARTIAL_STRUCTURE_PATHS") != 1)
						throw new SQLException("Expected one HiRDB partial XML path");
					partial.add(index);
					index.setIndexType(IndexType.Xml);
					String tag = getString(rs, "USING_UNIQUE_TAG");
					if (tag != null)
						index.getSpecifics().put("hirdb.PARTIAL_UNIQUE_TAG", tag);
				}
				String pluginType = getString(rs, "INDEX_TYPE_NAME");
				if (pluginType != null) {
					if (getString(rs, "INDEX_TYPE_OWNER") == null || rs.getInt("N_PARTIAL_STRUCTURE_PATHS") > 0)
						throw new SQLException("Unsupported HiRDB plugin index: " + name + " / " + pluginType);
					index.setIndexType("MASTER".equals(getString(rs, "INDEX_TYPE_OWNER")) && "IXXML".equals(pluginType)
							? IndexType.Xml
							: IndexType.Other);
					index.getSpecifics().put("hirdb.INDEX_TYPE_OWNER", getString(rs, "INDEX_TYPE_OWNER"));
					index.getSpecifics().put("hirdb.INDEX_TYPE_NAME", pluginType);
					String options = rs.getString("PLUGIN_DESCRIPTION");
					if (options != null)
						index.getSpecifics().put("hirdb.PLUGIN_DESCRIPTION", options);
				}
				if ("Y".equals(getString(rs, "EXCEPT_VALUES"))) {
					if (index.getIndexType() != null)
						throw new SQLException("Unsupported HiRDB excluded-value index kind: " + name);
					index.getSpecifics().put("hirdb.EXCEPT_VALUES", "Y");
					int excludedKeys = rs.getInt("N_EXCEPT_VALUES");
					if (excludedKeys != 1)
						throw new SQLException("HiRDB NULL exclusion requires one excluded key: " + excludedKeys);
					index.getSpecifics().put("hirdb.N_EXCEPT_VALUES", "1");
					excludedColumnCounts.put(index, rs.getInt("COLUMN_COUNT"));
				}
				String order = getString(rs, "ASC_DESC");
				if (pluginType == null) {
					Object free = rs.getObject("FREE_AREA");
					if (free != null)
						index.getSpecifics().put("hirdb.FREE_AREA", free.toString());
					String split = getString(rs, "SPLIT_OPT");
					if (split != null)
						index.getSpecifics().put("hirdb.SPLIT_OPT", split);
				}
				if (!"A".equals(order) && !"D".equals(order))
					throw new SQLException("Unknown HiRDB index order: " + order);
				index.getColumns().add(new ReferenceColumn(getString(rs, "COLUMN_NAME"))
						.setOrder("D".equals(order) ? Order.Desc : Order.Asc));
			}
		});
		if (!partial.isEmpty()) {
			execute(connection, getSqlNodeCache().getString("index-xml-paths.sql"), context,
					new HiRDBResultSetNextHandler() {
						@Override
						public void handleResultSetNext(ExResultSet rs) throws SQLException {
							var index = result.get(List.of(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME"),
									getString(rs, "INDEX_NAME")));
							if (index == null || !partial.contains(index))
								return;
							if (rs.getInt("PARTIAL_STRUCTURE_PATH_ORDER") != 1
									|| index.getSpecifics().containsKey("hirdb.PARTIAL_PATH"))
								throw new SQLException("Unexpected HiRDB partial XML path count");
							String path = rs.getString("PARTIAL_STRUCTURE_PATH");
							if (path == null || path.isBlank())
								throw new SQLException("Missing HiRDB partial XML path");
							index.getSpecifics().put("hirdb.PARTIAL_PATH", path);
							String type = getString(rs, "DATA_TYPE"), length = getString(rs, "DATA_LENGTH");
							if ("DECIMAL".equals(type)) {
								if (length == null || !length.matches("\\([0-9]+(?:, *[0-9]+)?\\)"))
									throw new SQLException("Invalid HiRDB partial decimal length: " + length);
								type += length.replace(" ", "");
							} else if ("VARCHAR".equals(type)) {
								if (length == null || !length.trim().matches("[0-9]+"))
									throw new SQLException("Invalid HiRDB partial character length: " + length);
								type += "(" + length.trim() + ")";
							} else if (!"INTEGER".equals(type) && !"FLOAT".equals(type))
								throw new SQLException("Unknown HiRDB partial XML key type: " + type);
							index.getSpecifics().put("hirdb.PARTIAL_TYPE", type);
						}
					});
			for (var index : partial)
				if (!index.getSpecifics().containsKey("hirdb.PARTIAL_PATH"))
					throw new IllegalStateException("Missing HiRDB partial XML metadata: " + index.getName());
		}
		if (!partitioned.isEmpty())
			execute(connection, getSqlNodeCache().getString("index-partitions.sql"), context,
					new HiRDBResultSetNextHandler() {
						@Override
						public void handleResultSetNext(ExResultSet rs) throws SQLException {
							var index = result.get(List.of(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME"),
									getString(rs, "INDEX_NAME")));
							if (index == null || !partitioned.contains(index))
								return;
							int count = rs.getInt("PARTITION_COUNT");
							if (count > 0)
								counts.put(index, count);
							if (rs.getInt("N_DIV_DIMENSION") == 2) {
								int width = rs.getInt("MATRIX_WIDTH");
								if (width < 2 || width != rs.getInt("MIN_MATRIX_WIDTH") || count < 4
										|| count % width != 0)
									throw new SQLException("Incomplete HiRDB matrix index shape");
								var previous = shapes.putIfAbsent(index, new int[] { count / width, width });
								if (previous != null && (previous[0] != count / width || previous[1] != width))
									throw new SQLException("Inconsistent HiRDB matrix index shape");
							}
							if (index.getPartitioning() == null)
								index.setPartitioning(new com.sqlapp.data.schemas.Partitioning());
							var parts = index.getPartitioning().getPartitions();
							int ordinal = rs.getInt("DIV_NO");
							if (ordinal != parts.size() + 1 || getString(rs, "RDAREA_NAME") == null)
								throw new SQLException("Incomplete HiRDB index partitions: " + index.getName());
							parts.add(new com.sqlapp.data.schemas.Partition("P" + ordinal)
									.setTableSpaceName(getString(rs, "RDAREA_NAME")));
						}
					});
		for (var index : partitioned)
			if (index.getPartitioning() == null || index.getPartitioning().getPartitions().size() < 2)
				throw new IllegalStateException("Missing HiRDB index partition rows: " + index.getName());
		for (var index : partitioned) {
			var parts = index.getPartitioning().getPartitions();
			if (counts.containsKey(index) && parts.size() != counts.get(index))
				throw new IllegalStateException("Incomplete HiRDB index placement count: " + index.getName());
			if (shapes.containsKey(index)) {
				var shape = shapes.get(index);
				var old = new ArrayList<>(parts);
				parts.clear();
				int n = 0;
				for (int row = 1; row <= shape[0]; row++) {
					var part = new com.sqlapp.data.schemas.Partition("P" + row);
					for (int cell = 1; cell <= shape[1]; cell++)
						part.getSubPartitions().add(new com.sqlapp.data.schemas.SubPartition("S" + cell)
								.setTableSpaceName(old.get(n++).getTableSpaceName()));
					parts.add(part);
				}
			}
		}
		for (Index index : result.values()) {
			Integer count = excludedColumnCounts.get(index);
			if (count != null && count != index.getColumns().size())
				throw new IllegalStateException("Incomplete HiRDB excluded-value index columns: " + index.getName());
		}
		for (var entry : columnCounts.entrySet())
			if (entry.getKey().getColumns().size() != entry.getValue())
				throw new IllegalStateException("Incomplete HiRDB index columns: " + entry.getKey().getName());
		return new ArrayList<>(result.values());
	}
}
