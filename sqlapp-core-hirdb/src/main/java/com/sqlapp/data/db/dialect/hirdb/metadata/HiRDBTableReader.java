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
import java.util.List;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.hirdb.HiRDB;
import com.sqlapp.data.db.metadata.*;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.ExResultSet;

/**
 * One dictionary query per table set. Physical attributes are retained for
 * inspection.
 */
public class HiRDBTableReader extends TableReader {
	/**
	 * Creates this HiRDB component.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBTableReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Table> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("tables.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema = getString(rs, "TABLE_SCHEMA");
				if (getReaderOptions().isExcludeSystemObjects() && "MASTER".equals(schema))
					return;
				Table table = createTable(getString(rs, "TABLE_NAME"));
				table.setSchemaName(schema);
				if ("GLOBAL TEMPORARY".equals(getString(rs, "TABLE_TYPE"))) {
					table.setTableType(Table.TableType.Temporary);
					String commitRows = getString(rs, "TMP_COMMIT_ROWS");
					if (!"D".equals(commitRows) && !"P".equals(commitRows))
						throw new SQLException("Unknown HiRDB temporary-table lifetime: " + commitRows);
					table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", commitRows);
				}
				table.setRemarks(getString(rs, "TABLE_COMMENT"));
				table.setTableSpaceName(getString(rs, "RDAREA_NAME"));
				for (String field : List.of("FREE_AREA", "FREE_PAGE", "ENQ_RESOURCE_SIZE")) {
					Object value = rs.getObject(field);
					if (value != null)
						table.getSpecifics().put("hirdb." + field, value.toString().trim());
				}
				if (table.getTableType() != Table.TableType.Temporary)
					table.getSpecifics().putIfAbsent("hirdb.ENQ_RESOURCE_SIZE", "R");
				String compression = getString(rs, "COMPRESS_TYPE");
				if (compression != null) {
					if (!"SD".equals(compression))
						throw new SQLException("Unsupported HiRDB table compression: " + compression);
					table.setCompression(true).setCompressionType("SUPPRESS DECIMAL");
				}
				int checkCount = rs.getInt("N_CHECK");
				table.getSpecifics().put("hirdb.N_CHECK", Integer.toString(checkCount));
				if (checkCount > 0 && ((HiRDB) getDialect()).getMetadataCharset() == null)
					throw new SQLException("Set " + HiRDB.METADATA_CHARSET_OPTION + " to read binary CHECK source for "
							+ schema + "." + table.getName());
				for (String field : List.of("FIX_TABLE", "DCOLUMN_NAME", "SHARED")) {
					String value = getString(rs, field);
					if (value != null && !value.isBlank())
						table.getSpecifics().put("hirdb." + field, value);
				}
				result.add(table);
			}
		});
		var partitioned = new java.util.HashMap<List<String>, Table>();
		var matrices = new java.util.IdentityHashMap<Table, HiRDBMatrixLayout>();
		for (Table table : result)
			if (table.getSpecifics().containsKey("hirdb.DCOLUMN_NAME"))
				partitioned.put(List.of(table.getSchemaName(), table.getName()), table);
		if (!partitioned.isEmpty())
			execute(connection, getSqlNodeCache().getString("partitions.sql"), context,
					new HiRDBResultSetNextHandler() {
						@Override
						public void handleResultSetNext(ExResultSet rs) throws SQLException {
							var table = partitioned
									.get(List.of(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME")));
							if (table == null)
								return;
							if (rs.getInt("N_DIV_DIMENSION") == 2) {
								if ((!"P".equals(getString(rs, "DIV_TYPE")) && !"M".equals(getString(rs, "DIV_TYPE")))
										|| getString(rs, "DCVALUES_TYPE") != null
										|| getString(rs, "DCVALUES2_TYPE") != null)
									throw new SQLException("Unsupported HiRDB matrix layout");
								var matrix = matrices.computeIfAbsent(table, t -> new HiRDBMatrixLayout());
								matrix.mixed = "M".equals(getString(rs, "DIV_TYPE"));
								if (rs.getInt("DIV_NO") != matrix.cells.size() + 1)
									throw new SQLException("Missing HiRDB matrix cell ordinal");
								String first = getString(rs, "DCVALUES"), second = getString(rs, "DCVALUES2");
								matrix.cells.add(new HiRDBMatrixLayout.Cell(first == null ? null : first.strip(),
										second == null ? null : second.strip(), getString(rs, "RDAREA_NAME")));
								return;
							}
							boolean hash = "H".equals(getString(rs, "DIV_TYPE"))
									|| "F".equals(getString(rs, "DIV_TYPE"));
							if ("F".equals(getString(rs, "DIV_TYPE")))
								table.getSpecifics().put("hirdb.FIX_HASH", "Y");
							if (hash && (!"HASH1".equals(getString(rs, "HASH_NAME")) || rs.getInt("KEY_COUNT") < 1
									|| getString(rs, "DCVALUES") != null))
								throw new SQLException("Unsupported HiRDB hash layout: " + table.getName());
							if ((!hash && !"P".equals(getString(rs, "DIV_TYPE"))) || getString(rs, "DCVALUES2") != null
									|| getString(rs, "DCVALUES_TYPE") != null || !("<=".equals(getString(rs, "DCOND"))
											|| "".equals(getString(rs, "DCOND")) && getString(rs, "DCVALUES") == null))
								throw new SQLException("Unsupported HiRDB partition scheme: " + table.getName());
							if (table.getPartitioning() == null) {
								var layout = new com.sqlapp.data.schemas.Partitioning(
										hash ? com.sqlapp.data.schemas.PartitioningType.Hash
												: com.sqlapp.data.schemas.PartitioningType.Range);
								layout.getPartitioningColumns().add(getString(rs, "DCOLUMN_NAME"));
								table.setPartitioning(layout);
								if (hash)
									table.getSpecifics().put("hirdb.HASH_NAME", getString(rs, "HASH_NAME"));
								if (hash && rs.getInt("KEY_COUNT") > 1)
									table.getSpecifics().put("hirdb.PARTITION_KEY_COUNT",
											Integer.toString(rs.getInt("KEY_COUNT")));
							}
							var parts = table.getPartitioning().getPartitions();
							int number = rs.getInt("DIV_NO");
							if (number != parts.size() + 1)
								throw new SQLException("Missing HiRDB partition rows: " + table.getName());
							String boundary = getString(rs, "DCVALUES");
							parts.add(new com.sqlapp.data.schemas.Partition("P" + number)
									.setTableSpaceName(getString(rs, "RDAREA_NAME"))
									.setHighValue(hash ? null : boundary == null ? "MAXVALUE" : boundary.strip())
									.setHighValueInclusive(true));
						}
					});
		if (!matrices.isEmpty()) {
			execute(connection, getSqlNodeCache().getString("matrix-keys.sql"), context,
					new HiRDBResultSetNextHandler() {
						@Override
						public void handleResultSetNext(ExResultSet rs) throws SQLException {
							var t = partitioned
									.get(List.of(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME")));
							var m = matrices.get(t);
							if (m == null)
								return;
							int number = rs.getInt("KEY_NO");
							var key = new HiRDBMatrixLayout.Key(getString(rs, "KEY_NAME"), rs.getInt("N_DIVISION"));
							if (rs.getObject("HASH_KEY_NO") != null) {
								int ordinal = rs.getInt("HASH_KEY_NO"), keyCount = rs.getInt("DIM_KEY_COUNT");
								String mode = getString(rs, "DIM_DIV_TYPE"), function = getString(rs, "DIM_HASH_NAME");
								if (keyCount < 1 || keyCount > 15 || m.hashKeyCount != 0 && m.hashKeyCount != keyCount
										|| !m.mixed || number != 2 || ordinal != m.hashKeys.size() + 1
										|| !("H".equals(mode) || "F".equals(mode)) || !"HASH1".equals(function)
										|| m.keys.containsKey(2) && m.keys.get(2).divisions() != key.divisions())
									throw new SQLException("Invalid HiRDB matrix hash keys");
								if (m.hashFunction != null
										&& (!m.hashFunction.equals(function) || m.fixedHash != "F".equals(mode)))
									throw new SQLException("Inconsistent HiRDB matrix hash definition");
								m.hashKeyCount = keyCount;
								m.hashFunction = function;
								m.fixedHash = "F".equals(mode);
								m.hashKeys.put(ordinal, key.name());
								m.keys.putIfAbsent(number, key);
							} else if (m.mixed && number != 1 || m.keys.putIfAbsent(number, key) != null)
								throw new SQLException("Unsupported HiRDB matrix keys");
						}
					});
			matrices.forEach((t, m) -> m.apply(t));
		}
		if (partitioned.values().stream().anyMatch(t -> t.getSpecifics().containsKey("hirdb.PARTITION_KEY_COUNT"))) {
			for (var t : partitioned.values())
				if (t.getSpecifics().containsKey("hirdb.PARTITION_KEY_COUNT"))
					t.getPartitioning().getPartitioningColumns().clear();
			execute(connection, getSqlNodeCache().getString("partition-keys.sql"), context,
					new HiRDBResultSetNextHandler() {
						@Override
						public void handleResultSetNext(ExResultSet rs) throws SQLException {
							var t = partitioned
									.get(List.of(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME")));
							if (t == null || !t.getSpecifics().containsKey("hirdb.PARTITION_KEY_COUNT"))
								return;
							if (rs.getInt("DIVCOL_ORDER") != t.getPartitioning().getPartitioningColumns().size() + 1)
								throw new SQLException("Missing HiRDB partition key ordinal");
							t.getPartitioning().getPartitioningColumns().add(getString(rs, "COLUMN_NAME"));
						}
					});
			for (var t : partitioned.values()) {
				String count = t.getSpecifics().remove("hirdb.PARTITION_KEY_COUNT");
				if (count != null && Integer.parseInt(count) != t.getPartitioning().getPartitioningColumns().size())
					throw new IllegalStateException("Incomplete HiRDB hash keys");
			}
		}
		for (Table table : partitioned.values())
			if (table.getPartitioning() == null
					|| table.getPartitioning().getPartitioningType() == com.sqlapp.data.schemas.PartitioningType.Range
							&& !"MAXVALUE".equals(table.getPartitioning().getPartitions().getLast().getHighValue()))
				throw new IllegalStateException("Missing HiRDB partition definitions: " + table.getName());
		return result;
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Table> tables)
			throws SQLException {
		super.setMetadataDetail(connection, context, tables);
		for (Table table : tables) {
			String expected = table.getSpecifics().get("hirdb.N_CHECK");
			if (expected != null && Integer.parseInt(expected) != table.getConstraints().getCheckConstraints().size())
				throw new SQLException(
						"Incomplete HiRDB CHECK metadata: " + table.getSchemaName() + "." + table.getName());
		}
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new HiRDBColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new HiRDBIndexReader(getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return new HiRDBPrimaryKeyReader(getDialect());
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return new HiRDBForeignKeyReader(getDialect());
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return new HiRDBCheckConstraintReader(getDialect());
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
