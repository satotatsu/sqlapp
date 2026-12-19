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
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.jdbc.metadata.JdbcColumnReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Uses one JDBC getColumns call plus one set-based catalog query for abstract
 * types and array bounds. Never queries per column.
 */
public class HiRDBColumnReader extends JdbcColumnReader {
	private record LobAllocation(Column column, String component, int level, int ordinal, int count, String area) {
	}

	/**
	 * Creates this HiRDB component.
	 *
	 * @param dialect
	 *            owning dialect
	 */
	public HiRDBColumnReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Column> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		Object schemas = context.getOrDefault("schemaName", getSchemaName());
		Object tables = context.get("tableName");
		Object columns = context.getOrDefault("columnName", getColumnName());
		try {
			DatabaseMetaData metadata = connection.getMetaData();
			List<Column> result = new ArrayList<>();
			List<Column> generated = new ArrayList<>();
			var allocations = new ArrayList<LobAllocation>();
			var nested = new java.util.HashSet<Column>();
			// Generic JdbcColumnReader uses only the first member of a table selection.
			// Broaden multi-value patterns and filter the returned set in memory instead.
			try (ExResultSet rs = new ExResultSet(metadata.getColumns(null, pattern(metadata, schemas),
					pattern(metadata, tables), pattern(metadata, columns)))) {
				while (rs.next()) {
					if (!matches(schemas, getString(rs, "TABLE_SCHEM")) || !matches(tables, getString(rs, "TABLE_NAME"))
							|| !matches(columns, getString(rs, "COLUMN_NAME")))
						continue;
					Column column = createColumn(rs);
					if ("YES".equalsIgnoreCase(getString(rs, "IS_GENERATEDCOLUMN")))
						generated.add(column);
					result.add(column);
				}
			}
			if (!result.isEmpty()) {
				var unresolved = new java.util.HashMap<List<String>, Column>();
				var columnsByName = new java.util.HashMap<List<String>, Column>();
				for (var column : result) {
					columnsByName.put(List.of(column.getSchemaName(), column.getTableName(), column.getName()), column);
					if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.OTHER)
						unresolved.put(List.of(column.getSchemaName(), column.getTableName(), column.getName()),
								column);
				}
				execute(connection, getSqlNodeCache().getString("column-types.sql"), context,
						new HiRDBResultSetNextHandler() {
							@Override
							public void handleResultSetNext(ExResultSet rs) throws SQLException {
								var key = List.of(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME"),
										getString(rs, "COLUMN_NAME"));
								var column = columnsByName.get(key);
								if (column == null)
									return;
								for (String field : List.of("DEFAULT_COLUMN", "SYSTEM_GENERATED", "SUPPRESS_INF",
										"COMPRESS_COLUMN"))
									if ("Y".equals(getString(rs, field)))
										column.getSpecifics().put("hirdb." + field, "Y");
								for (String field : List.of("RECOVERY_TYPE", "UPDATABLE", "RESERVED_COLUMN")) {
									String value = getString(rs, field);
									if (value != null)
										column.getSpecifics().put("hirdb." + field, value);
								}
								if ("Y".equals(column.getSpecifics().get("hirdb.DEFAULT_COLUMN"))) {
									if ("Y".equals(getString(rs, "DEFAULT_CLAUSE")))
										throw new SQLException("Conflicting HiRDB default clauses: " + key);
									column.setDefaultValue(null);
								}
								if ("Y".equals(column.getSpecifics().get("hirdb.SYSTEM_GENERATED"))) {
									if (column.getDataType() != com.sqlapp.data.db.datatype.DataType.DATE
											&& column.getDataType() != com.sqlapp.data.db.datatype.DataType.TIME)
										throw new SQLException("Invalid HiRDB SYSTEM GENERATED type: " + key);
									column.setIdentity(false);
								}
								String charset = getString(rs, "CHARSET_NAME");
								if (charset != null) {
                                    column.setCharacterSet(charset);
                                    String owner=getString(rs,"CHARSET_SCHEMA");
                                    if(owner!=null)column.getSpecifics().put("hirdb.CHARSET_SCHEMA",owner);
                                }
								if (getString(rs, "COMPRESS_PARTITION_SIZE") != null)
									column.getSpecifics().put("hirdb.COMPRESS_PARTITION_BYTES", Long.toString(
											byteSize(rs, "COMPRESS_PARTITION_SIZE", "COMPRESS_PARTITION_SIZE_TYPE")));
								if (getString(rs, "LOB_LENGTH") != null)
									column.setLength(byteSize(rs, "LOB_LENGTH", "LOB_LENGTH_TYPE"));
								String area = getString(rs, "LOB_RDAREA");
								String component = getString(rs, "LOB_COMPONENT_NAME");
								if (component != null) {
									int ordinal = rs.getInt("LOB_DIV_NO"),
											count = Math.max(rs.getInt("PARTITION_COUNT"), 1);
									if (ordinal < 1 || ordinal > count || area == null)
										throw new SQLException("Invalid HiRDB UDT LOB allocation: " + key);
									allocations.add(new LobAllocation(column, component, rs.getInt("LOB_N_LEVEL"),
											ordinal, count, area));
									area = null;
								}
								if (area != null) {
									int ordinal = rs.getInt("LOB_DIV_NO"), count = rs.getInt("PARTITION_COUNT");
									String prefix = count > 1 ? "hirdb.LOB_PARTITION." : "hirdb.LOB_RDAREA";
									String name = prefix + (count > 1 ? ordinal : "");
									long actual = column.getSpecifics().keySet().stream()
											.filter(k -> k.startsWith(prefix)).count();
									if (ordinal != actual + 1 || ordinal > Math.max(count, 1)
											|| column.getSpecifics().putIfAbsent(name, area) != null)
										throw new SQLException("Incomplete HiRDB BLOB placement: " + key);
									if (count > 1)
										column.getSpecifics().put("hirdb.LOB_PARTITION_COUNT", Integer.toString(count));
								}
								Object maxValue = rs.getObject("MAX_ELM");
								if (maxValue != null) {
									int maxElements = ((Number) maxValue).intValue();
									if (maxElements < 2 || maxElements > 30000)
										throw new SQLException("Invalid HiRDB array bound: " + key);
									column.setArrayDimension(1).setArrayDimensionLowerBound(1)
											.setArrayDimensionUpperBound(maxElements);
								}
								if (!unresolved.containsKey(key))
									return;
								String owner = getString(rs, "UDT_OWNER"), name = getString(rs, "UDT_NAME");
								boolean plugin = getString(rs, "PLUGIN_TYPE_NAME") != null;
								String description = rs.getString("PLUGIN_DESCRIPTION");
								if (description != null)
									column.getSpecifics().put("hirdb.PLUGIN_DESCRIPTION", description);
								if (owner != null && name != null && !("MASTER".equals(owner) && "XML".equals(name))
										&& (plugin || !"MASTER".equals(owner))) {
									Object lobCount = rs.getObject("UDT_LOB_COUNT");
									if (lobCount == null || rs.getInt("UDT_LARGE_BINARY_COUNT") > 0)
										throw new SQLException(
												"Nested, large-binary or unresolved HiRDB UDT columns are not implemented: "
														+ key);
									if (plugin)
										column.getSpecifics().put("hirdb.PLUGIN_TYPE", "Y");
									column.setDataType(plugin
											? com.sqlapp.data.db.datatype.DataType.OTHER
											: com.sqlapp.data.db.datatype.DataType.STRUCT).setDataTypeName(name)
											.setLength((Long) null).setScale((Integer) null);
									column.getSpecifics().put("hirdb.UDT_LOB_COUNT", lobCount.toString());
									if (rs.getInt("UDT_ADT_COUNT") > 0 || getString(rs, "UDT_PARENT_NAME") != null)
										nested.add(column);
									column.getSpecifics().put("hirdb.UDT_OWNER", owner);
									column.getSpecifics().put("hirdb.UDT_NAME", name);
									unresolved.remove(key);
									return;
								}
								if (!"MASTER".equals(owner) || !"XML".equals(name))
									throw new SQLException("Unsupported HiRDB abstract column type/options: " + key
											+ " / " + owner + "." + name);
								getDialect().setDbType("XML", null, null, column);
								column.setLength((Long) null).setScale((Integer) null);
								unresolved.remove(key);
							}
						});
				if (!unresolved.isEmpty())
					throw new SQLException("Unresolved HiRDB column types: " + unresolved.keySet());
			}
			var graph = new HiRDBLobPaths();
			if (!nested.isEmpty())
				execute(connection, getSqlNodeCache().getString("lob-type-paths.sql"), context,
						new HiRDBResultSetNextHandler() {
							@Override
							public void handleResultSetNext(ExResultSet rs) throws SQLException {
								var type = List.of(getString(rs, "TYPE_SCHEMA"), getString(rs, "TYPE_NAME"));
								var attributes = graph.attributes.computeIfAbsent(type, k -> new ArrayList<>());
								graph.counts.put(type, rs.getInt("N_ATTR"));
								if (rs.getInt("N_LARGE_BINARY_ATTR") > 0)
									graph.largeBinary.add(type);
								if (getString(rs, "SOURCE_NAME") != null)
									graph.parents.put(type,
											List.of(getString(rs, "SOURCE_SCHEMA"), getString(rs, "SOURCE_NAME")));
								if (getString(rs, "OBJECT_NAME") != null) {
									if (rs.getInt("ORDINAL_POSITION") != attributes.size() + 1)
										throw new SQLException("Missing HiRDB type attribute ordinal");
									String udt = getString(rs, "UDT_NAME");
									attributes.add(new HiRDBLobPaths.Attribute(getString(rs, "OBJECT_NAME"),
											getString(rs, "DATA_TYPE"),
											udt == null ? null : List.of(getString(rs, "UDT_OWNER"), udt)));
								}
							}
						});
			for (var allocation : allocations) {
				String path = allocation.component();
				if (nested.contains(allocation.column())) {
					var paths = graph.paths(List.of(allocation.column().getSpecifics().get("hirdb.UDT_OWNER"),
							allocation.column().getSpecifics().get("hirdb.UDT_NAME")));
					var matches = paths.stream().filter(v -> {
						var names = v.split("\\.\\.");
						return names.length == allocation.level() + 1
								&& names[names.length - 1].equals(allocation.component());
					}).toList();
					if (matches.size() != 1)
						throw new SQLException("Ambiguous or missing HiRDB LOB attribute path: "
								+ allocation.column().getName() + "/" + allocation.component());
					path = matches.getFirst();
				} else if (allocation.level() != 0)
					throw new SQLException("Unexpected HiRDB LOB attribute depth");
				String prefix = allocation.count() > 1 ? "hirdb.LOB_ATTRIBUTE_PARTITION." + path + "."
						: "hirdb.LOB_ATTRIBUTE." + path;
				var values = allocation.column().getSpecifics();
				long seen = allocation.count() > 1 ? values.keySet().stream().filter(k -> k.startsWith(prefix)).count()
						: values.containsKey(prefix) ? 1 : 0;
				if (allocation.ordinal() != seen + 1
						|| values.putIfAbsent(prefix + (allocation.count() > 1 ? allocation.ordinal() : ""),
								allocation.area()) != null)
					throw new SQLException("Duplicate or missing HiRDB UDT LOB partition ordinal");
				if (allocation.count() > 1)
					values.put("hirdb.UDT_LOB_PARTITION_COUNT." + path, Integer.toString(allocation.count()));
			}
			for (Column column : result) {
				String partitionCount = column.getSpecifics().remove("hirdb.LOB_PARTITION_COUNT");
				if (partitionCount != null && Long.parseLong(partitionCount) != column.getSpecifics().keySet().stream()
						.filter(k -> k.startsWith("hirdb.LOB_PARTITION.")).count())
					throw new SQLException("Missing HiRDB BLOB partition placement");
				var allocatedPaths = new java.util.HashSet<String>();
				for (String key : new java.util.ArrayList<>(column.getSpecifics().keySet())) {
					if (key.startsWith("hirdb.LOB_ATTRIBUTE."))
						allocatedPaths.add(key.substring("hirdb.LOB_ATTRIBUTE.".length()));
					else if (key.startsWith("hirdb.UDT_LOB_PARTITION_COUNT.")) {
						String path = key.substring("hirdb.UDT_LOB_PARTITION_COUNT.".length());
						int total = Integer.parseInt(column.getSpecifics().remove(key));
						if (total != column.getSpecifics().keySet().stream()
								.filter(k -> k.startsWith("hirdb.LOB_ATTRIBUTE_PARTITION." + path + ".")).count())
							throw new SQLException("Incomplete HiRDB UDT LOB partition layout");
						allocatedPaths.add(path);
					}
				}
				String count = column.getSpecifics().remove("hirdb.UDT_LOB_COUNT");
				int expected = nested.contains(column)
						? graph.paths(List.of(column.getSpecifics().get("hirdb.UDT_OWNER"),
								column.getSpecifics().get("hirdb.UDT_NAME"))).size()
						: count == null ? 0 : Integer.parseInt(count);
				if (count != null && expected != allocatedPaths.size())
					throw new SQLException("Incomplete HiRDB UDT LOB allocation: " + column.getName());
			}
			for (Column column : generated)
				if (!"Y".equals(column.getSpecifics().get("hirdb.SYSTEM_GENERATED")))
					throw new SQLException("Unresolved HiRDB generated column: " + column.getName());
			return result;
		} catch (SQLException ex) {
			throw new IllegalStateException("Cannot read HiRDB columns", ex);
		}
	}

	@Override
	protected void doGetAllAfter(Connection connection, List<Column> columns) {
		// Native qualified UDT identities are already resolved by the single column-set
		// join.
		// Do not scan every schema type again through JdbcColumnReader's generic
		// enrichment.
	}

	private static boolean matches(Object selection, String value) {
		if (selection == null || "".equals(selection))
			return true;
		if (selection instanceof Collection<?> names)
			return names.isEmpty() || names.contains(value);
		return selection.equals(value);
	}

	private static long byteSize(ExResultSet rs, String field, String unitField) throws SQLException {
		try {
			long value = Long.parseLong(rs.getString(field).strip());
			String unit = rs.getString(unitField);
			long factor = unit == null || unit.isBlank() ? 1 : switch (unit.strip()) {
			case "K" -> 1024L;
			case "M" -> 1048576L;
			case "G" -> 1073741824L;
			default -> throw new SQLException("Unknown HiRDB size unit: " + unit);
			};
			long bytes = Math.multiplyExact(value, factor);
			if (bytes < 1 || bytes > 2147483648L)
				throw new SQLException("HiRDB byte size out of range: " + bytes);
			return Math.min(bytes, Integer.MAX_VALUE);
		} catch (NumberFormatException | ArithmeticException ex) {
			throw new SQLException("Invalid HiRDB size in " + field, ex);
		}
	}

	private static String pattern(DatabaseMetaData metadata, Object selection) throws SQLException {
		if (selection instanceof Collection<?> names)
			selection = names.size() == 1 ? names.iterator().next() : null;
		if (selection == null || "".equals(selection))
			return null;
		String name = selection.toString();
        // Installed 10-00 JDBC getColumns loses multi-byte exact-name matches.
        // Fetch one broader result set and retain exact canonical matches above.
        if(name.codePoints().anyMatch(c->c>127))return null;
        String escape = metadata.getSearchStringEscape();
		if (escape == null || escape.isEmpty())
			return name.contains("_") || name.contains("%") ? null : name;
		return name.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%");
	}

	@Override
	protected Column createColumn(ExResultSet rs) throws SQLException {
		Column column = super.createColumn(rs);
		String nativeType = getString(rs, "TYPE_NAME");
		if (nativeType == null || !getDialect().setDbType(nativeType, column.getLength(), column.getScale(), column))
			throw new SQLException("Unsupported HiRDB column type: " + nativeType + " on " + column.getName());
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.INTERVAL_YEAR_TO_DAY
				|| column.getDataType() == com.sqlapp.data.db.datatype.DataType.INTERVAL_HOUR_TO_SECOND)
			column.setLength((Long) null).setScale((Integer) null);
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.SQLXML)
			column.setLength((Long) null).setScale((Integer) null);
		return column;
	}
}
