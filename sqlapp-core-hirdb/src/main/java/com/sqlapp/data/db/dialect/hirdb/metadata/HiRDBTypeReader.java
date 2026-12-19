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

import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.*;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Reads UDT attributes in one query and source-backed member declarations in a
 * second batch.
 */
public class HiRDBTypeReader extends TypeReader {
	/**
	 * Creates a reader.
	 *
	 * @param dialect owning dialect
	 */
	public HiRDBTypeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return null;
	}

	@Override
	protected List<Type> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		Map<List<String>, Type> result = new LinkedHashMap<>();
		Map<List<String>, Integer> counts = new HashMap<>(), methodCounts = new HashMap<>();
		execute(connection, getSqlNodeCache().getString("types.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema = getString(rs, "TYPE_SCHEMA"), name = getString(rs, "TYPE_NAME");
				if (getReaderOptions().isExcludeSystemObjects() && "MASTER".equals(schema))
					return;
				var key = List.of(schema, name);
				Type type = result.get(key);
				if (type == null) {
					type = new Type(name);
					type.setSchemaName(schema);
					type.setRemarks(getString(rs, "TYPE_COMMENT"));
					String visibility = getString(rs, "CONSTRUCTOR_VISIBILITY");
					if (visibility == null)
						throw new SQLException("Missing HiRDB UDT constructor: " + key);
					type.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", visibility);
					if (getString(rs, "SOURCE_NAME") != null) {
						type.getSpecifics().put("hirdb.SOURCE_SCHEMA", getString(rs, "SOURCE_SCHEMA"));
						type.getSpecifics().put("hirdb.SOURCE_NAME", getString(rs, "SOURCE_NAME"));
					}
					result.put(key, type);
					counts.put(key, rs.getInt("N_ATTR"));
					if (rs.getInt("N_METHODS") > 0)
						methodCounts.put(key, rs.getInt("N_METHODS"));
				}
				String attribute = getString(rs, "OBJECT_NAME");
				if (attribute == null)
					return;
				if (rs.getInt("ORDINAL_POSITION") != type.getColumns().size() + 1)
					throw new SQLException("Missing HiRDB UDT attributes: " + key);
				var decoded = HiRDBRoutineSupport.readParameter(getDialect(), rs);
				var column = new TypeColumn(attribute).setDataType(decoded.getDataType())
						.setDataTypeName(decoded.getDataTypeName()).setLength(decoded.getLength())
						.setScale(decoded.getScale());
				column.getSpecifics().putAll(decoded.getSpecifics());
				column.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", getString(rs, "ENCAPSULATION_LEVEL"));
				if ("Y".equals(getString(rs, "NO_SPLIT")))
					column.getSpecifics().put("hirdb.NO_SPLIT", "Y");
				column.setRemarks(getString(rs, "DATA_COMMENT"));
				type.getColumns().add(column);
			}
		});
		for (var entry : result.entrySet())
			if (entry.getValue().getColumns().size() != counts.get(entry.getKey()))
				throw new IllegalStateException("Incomplete HiRDB UDT: " + entry.getKey());
		if (!methodCounts.isEmpty()) {
			Map<List<String>, List<String>> declarations = new HashMap<>();
			execute(connection, getSqlNodeCache().getString("type-methods.sql"), context,
					new HiRDBResultSetNextHandler() {
						@Override
						public void handleResultSetNext(ExResultSet rs) throws SQLException {
							var key = List.of(getString(rs, "ROUTINE_SCHEMA"), getString(rs, "ROUTINE_ADT_NAME"));
							if (!methodCounts.containsKey(key))
								return;
							if ("N".equals(getString(rs, "ROUTINE_VALID")))
								throw new SQLException("Invalid HiRDB UDT method: " + key);
							String visibility = getString(rs, "ENCAPSULATION_LEVEL");
							if (visibility == null || !Set.of("PRIVATE", "PUBLIC", "PROTECTED").contains(visibility))
								throw new SQLException("Invalid HiRDB method visibility");
							String source = HiRDBSourceSupport.decode(
									(com.sqlapp.data.db.dialect.hirdb.HiRDB) getDialect(), rs.getBytes("DEF_SOURCE"),
									rs.getInt("SOURCE_SIZE"), key.toString());
							if (!source.matches("(?is)\\s*(?:FUNCTION|PROCEDURE)\\b.*"))
								throw new SQLException("Incomplete HiRDB UDT method source: " + key);
							var members = declarations.computeIfAbsent(key, k -> new ArrayList<>());
							members.add(visibility + " " + source);
							String prefix = "hirdb.EXTERNAL_METHOD." + members.size() + ".";
							for (String field : List.of("EXTERNAL_LANGUAGE", "EXTERNAL_NAME", "PARAMETER_STYLE",
									"SPECIFIC_NAME")) {
								String value = getString(rs, field);
								if (value != null)
									result.get(key).getSpecifics().put(prefix + field, value);
							}
						}
					});
			for (var entry : methodCounts.entrySet()) {
				var methods = declarations.get(entry.getKey());
				if (methods == null || methods.size() != entry.getValue())
					throw new IllegalStateException("Missing HiRDB UDT methods: " + entry.getKey());
				var type = result.get(entry.getKey());
				String base = getDialect().createSqlFactoryRegistry()
						.createSql(type, com.sqlapp.data.db.sql.SqlType.CREATE).getFirst().getSqlText();
				type.setDefinition(type.getColumns().isEmpty() ? base + " (" + String.join(",", methods) + ")"
						: base.substring(0, base.length() - 1) + "," + String.join(",", methods) + ")");
			}
		}
		return new ArrayList<>(result.values());
	}
}
