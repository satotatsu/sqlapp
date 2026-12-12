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
 * Uses one JDBC getColumns call and, for abstract types, one set-based catalog
 * query for the requested set. Never queries per column.
 */
public class HiRDBColumnReader extends JdbcColumnReader {
	/**
	 * Creates this HiRDB component.
	 * 
	 * @param dialect owning dialect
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
			// Generic JdbcColumnReader uses only the first member of a table selection.
			// Broaden multi-value patterns and filter the returned set in memory instead.
			try (ExResultSet rs = new ExResultSet(metadata.getColumns(null, pattern(metadata, schemas),
					pattern(metadata, tables), pattern(metadata, columns)))) {
				while (rs.next()) {
					if (!matches(schemas, getString(rs, "TABLE_SCHEM")) || !matches(tables, getString(rs, "TABLE_NAME"))
							|| !matches(columns, getString(rs, "COLUMN_NAME")))
						continue;
					Column column = createColumn(rs);
					validateGeneratedColumn(rs, column);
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
								if (!"MASTER".equals(owner) || !"XML".equals(name)
										|| rs.getString("PLUGIN_DESCRIPTION") != null)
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
			return result;
		} catch (SQLException ex) {
			throw new IllegalStateException("Cannot read HiRDB columns", ex);
		}
	}

	private static boolean matches(Object selection, String value) {
		if (selection == null || "".equals(selection))
			return true;
		if (selection instanceof Collection<?> names)
			return names.isEmpty() || names.contains(value);
		return selection.equals(value);
	}

	private static String pattern(DatabaseMetaData metadata, Object selection) throws SQLException {
		if (selection instanceof Collection<?> names)
			selection = names.size() == 1 ? names.iterator().next() : null;
		if (selection == null || "".equals(selection))
			return null;
		String name = selection.toString(), escape = metadata.getSearchStringEscape();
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
