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
package com.sqlapp.data.db.dialect.hirdb.sql;

import java.util.Set;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.util.AbstractSqlBuilder;

/** Native column attributes shared by CREATE TABLE and ALTER ADD COLUMN. */
final class HiRDBColumnSupport {
	private HiRDBColumnSupport() {
	}

	static boolean enabled(Column column, String name) {
		String value = column.getSpecifics().get("hirdb." + name);
		if (value != null && !Set.of("Y", "N").contains(value))
			throw new IllegalArgumentException("hirdb." + name + " must be Y or N");
		return "Y".equals(value);
	}

	static java.util.Map<String, java.util.List<String>> attributePartitions(Column column) {
		String prefix = "hirdb.LOB_ATTRIBUTE_PARTITION.";
		var paths = new java.util.TreeSet<String>();
		for (String key : column.getSpecifics().keySet())
			if (key.startsWith(prefix)) {
				int end = key.lastIndexOf('.');
				if (end <= prefix.length())
					throw new IllegalArgumentException("Invalid HiRDB partitioned LOB attribute key: " + key);
				paths.add(key.substring(prefix.length(), end));
			}
		var result = new java.util.TreeMap<String, java.util.List<String>>();
		for (String path : paths)
			result.put(path, HiRDBPlacementSupport.areas(column.getSpecifics(), prefix + path + "."));
		return result;
	}

	static void validate(Column column) {
		var type = column.getDataType();
		var values = column.getSpecifics();
		if (values.containsKey("hirdb.PLUGIN_TYPE")
				&& (!enabled(column, "PLUGIN_TYPE") || type != DataType.OTHER && type != DataType.STRUCT))
			throw new IllegalArgumentException("PLUGIN_TYPE=Y requires a qualified abstract column");
		if (values.containsKey("hirdb.PLUGIN_DESCRIPTION") && type != DataType.SQLXML
				&& !enabled(column, "PLUGIN_TYPE"))
			throw new IllegalArgumentException("Column PLUGIN_DESCRIPTION requires a plugin-provided type");
		boolean defaults = enabled(column, "DEFAULT_COLUMN"), generated = enabled(column, "SYSTEM_GENERATED");
		if (defaults && (!column.isNotNull() || column.getDefaultValue() != null || column.getArrayDimension() != 0
				|| Set.of(DataType.SQLXML, DataType.OTHER, DataType.STRUCT).contains(type)))
			throw new IllegalArgumentException(
					"HiRDB WITH DEFAULT requires NOT NULL, no DEFAULT expression and a scalar native type");
		if (generated && (!defaults || (type != DataType.DATE && type != DataType.TIME)))
			throw new IllegalArgumentException("HiRDB SYSTEM GENERATED requires DATE/TIME WITH DEFAULT");
		if (enabled(column, "SUPPRESS_INF")) {
			if (!Set.of(DataType.CHAR, DataType.NCHAR).contains(type) || column.getArrayDimension() != 0
					|| column.getTable() != null && HiRDBPhysicalSupport.fixed(column.getTable()))
				throw new UnsupportedOperationException(
						"HiRDB SUPPRESS requires a fixed character column in a non-FIX table");
			if (column.getLength() == null || column.getLength() < (type == DataType.NCHAR ? 3 : 5))
				throw new IllegalArgumentException("HiRDB SUPPRESS would be ineffective for this column length");
		}
		String area = values.get("hirdb.LOB_RDAREA"), recovery = values.get("hirdb.RECOVERY_TYPE");
		var partitions = HiRDBPlacementSupport.areas(values, "hirdb.LOB_PARTITION.");
		if (type == DataType.BLOB && column.getTable() != null && column.getTable().getPartitioning() != null
				&& partitions.isEmpty())
			throw new IllegalArgumentException("Use hirdb.LOB_PARTITION for a partitioned BLOB column");
		if (!partitions.isEmpty()) {
			if (type != DataType.BLOB || area != null || column.getTable() == null
					|| column.getTable().getPartitioning() == null
					|| partitions.size() != HiRDBPlacementSupport.count(column.getTable()))
				throw new IllegalArgumentException(
						"HiRDB divided BLOB requires one explicit LOB RD area per table partition");
			if (new java.util.HashSet<>(partitions).size() != partitions.size())
				throw new IllegalArgumentException("HiRDB divided LOB RD areas must be distinct");
		}
		var attributes = new java.util.TreeMap<String, String>();
		values.forEach((key, value) -> {
			if (key.startsWith("hirdb.LOB_ATTRIBUTE."))
				attributes.put(key.substring("hirdb.LOB_ATTRIBUTE.".length()), value);
		});
		var dividedAttributes = attributePartitions(column);
		for (var attribute : dividedAttributes.entrySet()) {
			String path = attribute.getKey();
			var areas = attribute.getValue();
			if (path.isBlank() || java.util.Arrays.stream(path.split("\\.\\.", -1)).anyMatch(String::isBlank)
					|| attributes.containsKey(path))
				throw new IllegalArgumentException("Invalid or conflicting HiRDB LOB attribute path");
			if (column.getTable() == null || column.getTable().getPartitioning() == null
					|| areas.size() != HiRDBPlacementSupport.count(column.getTable())
					|| new java.util.HashSet<>(areas).size() != areas.size())
				throw new IllegalArgumentException(
						"HiRDB divided UDT LOB requires one distinct LOB area per table cell");
		}
		if (!attributes.isEmpty() || !dividedAttributes.isEmpty()) {
			if (type != DataType.STRUCT && type != DataType.OTHER || area != null || column.getArrayDimension() != 0)
				throw new IllegalArgumentException("HiRDB LOB attribute allocation requires a scalar UDT column");
			if (column.getTable() != null && column.getTable().getPartitioning() != null && !attributes.isEmpty())
				throw new IllegalArgumentException("Use LOB_ATTRIBUTE_PARTITION for partitioned UDT LOB storage");
			attributes.forEach((name, value) -> {
				if (name.isBlank() || java.util.Arrays.stream(name.split("\\.\\.", -1)).anyMatch(String::isBlank)
						|| value == null || value.isBlank())
					throw new IllegalArgumentException("LOB attribute allocation requires attribute and RD area names");
			});
			if (recovery != null && !Set.of("A", "P", "N").contains(recovery))
				throw new IllegalArgumentException("hirdb.RECOVERY_TYPE must be A, P or N");
		} else if (type == DataType.BLOB) {
			if (partitions.isEmpty() && (area == null || area.isBlank()))
				throw new IllegalArgumentException("Set hirdb.LOB_RDAREA for a HiRDB BLOB column");
			if (recovery != null && !Set.of("A", "P", "N").contains(recovery))
				throw new IllegalArgumentException("hirdb.RECOVERY_TYPE must be A, P or N");
		} else if (area != null || recovery != null) {
			throw new UnsupportedOperationException(
					"HiRDB LOB placement/recovery is implemented only for direct BLOB columns");
		}
		if (enabled(column, "COMPRESS_COLUMN")) {
			if (!Set.of(DataType.BINARY, DataType.VARBINARY, DataType.SQLXML).contains(type)
					|| column.getArrayDimension() != 0)
				throw new UnsupportedOperationException("HiRDB COMPRESSED requires BINARY or XML");
			if (type != DataType.SQLXML && (column.getLength() == null || column.getLength() < 256))
				throw new IllegalArgumentException("HiRDB compressed BINARY must have length >= 256");
			String bytes = values.get("hirdb.COMPRESS_PARTITION_BYTES");
			if (bytes != null) {
				if (!bytes.matches("[0-9]+"))
					throw new IllegalArgumentException("Invalid compression partition bytes: " + bytes);
				long size = Long.parseLong(bytes);
				if (size < (type == DataType.SQLXML ? 1048576 : 32000) || size > Integer.MAX_VALUE)
					throw new IllegalArgumentException("HiRDB compression partition size is out of range");
			}
		} else if (values.containsKey("hirdb.COMPRESS_PARTITION_BYTES")) {
			throw new IllegalArgumentException("Compression partition bytes require COMPRESS_COLUMN=Y");
		}
		String update = values.get("hirdb.UPDATABLE"), reserved = values.get("hirdb.RESERVED_COLUMN");
		if (update != null && !Set.of("U", "N").contains(update))
			throw new IllegalArgumentException("UPDATABLE must be U (UPDATE) or N (UPDATE ONLY FROM NULL)");
		if (reserved != null && (!"R".equals(reserved) || type != DataType.CHAR || column.getCharacterSet() != null
				|| column.getTable() == null || !HiRDBPhysicalSupport.fixed(column.getTable()) || update != null
				|| column.getDefaultValue() != null || defaults || generated || column.getCheckConstraint() != null
				|| column.getArrayDimension() != 0))
			throw new IllegalArgumentException(
					"RESERVED_COLUMN=R requires a plain CHAR column in a FIX table without defaults, UPDATE or constraints");
		if ("N".equals(update) && (column.isNotNull() || type == DataType.BLOB
				|| Set.of(DataType.BINARY, DataType.VARBINARY).contains(type) && column.getLength() != null
						&& column.getLength() > 32000
				|| column.getTable() != null && HiRDBPhysicalSupport.fixed(column.getTable())))
			throw new IllegalArgumentException(
					"UPDATE ONLY FROM NULL requires a nullable non-FIX column without BLOB or large BINARY");
	}

	static void addStorage(Column column, AbstractSqlBuilder<?> builder) {
		var values = column.getSpecifics();
		if (enabled(column, "SUPPRESS_INF"))
			builder._add(" SUPPRESS");
		var attributes = new java.util.TreeMap<String, String>();
		values.forEach((key, value) -> {
			if (key.startsWith("hirdb.LOB_ATTRIBUTE."))
				attributes.put(key.substring("hirdb.LOB_ATTRIBUTE.".length()), value);
		});
		var dividedAttributes = attributePartitions(column);
		var partitions = HiRDBPlacementSupport.areas(values, "hirdb.LOB_PARTITION.");
		if (values.get("hirdb.LOB_RDAREA") != null || !attributes.isEmpty() || !partitions.isEmpty()
				|| !dividedAttributes.isEmpty()) {
			String recovery = values.get("hirdb.RECOVERY_TYPE");
			if (recovery != null)
				builder._add(" RECOVERY ")._add(switch (recovery) {
				case "A" -> "ALL";
				case "P" -> "PARTIAL";
				default -> "NO";
				});
			if (!partitions.isEmpty())
				HiRDBPlacementSupport.append(partitions, column.getTable(), builder);
			else if (attributes.isEmpty() && dividedAttributes.isEmpty())
				builder._add(" IN ").name(values.get("hirdb.LOB_RDAREA"));
			else {
				builder._add(" ALLOCATE(");
				int i = 0;
				var paths = new java.util.TreeSet<String>();
				paths.addAll(attributes.keySet());
				paths.addAll(dividedAttributes.keySet());
				for (String path : paths) {
					builder.comma(i++ > 0);
					int level = 0;
					for (String component : path.split("\\.\\.")) {
						if (level++ > 0)
							builder._add("..");
						builder.name(component);
					}
					if (dividedAttributes.containsKey(path))
						HiRDBPlacementSupport.append(dividedAttributes.get(path), column.getTable(), builder);
					else
						builder._add(" IN ").name(attributes.get(path));
				}
				builder._add(")");
			}
		}
		if (values.containsKey("hirdb.PLUGIN_DESCRIPTION"))
			builder._add(" PLUGIN '")._add(values.get("hirdb.PLUGIN_DESCRIPTION").replace("'", "''"))._add("'");

		if (enabled(column, "COMPRESS_COLUMN")) {
			builder._add(" COMPRESSED");
			if (values.get("hirdb.COMPRESS_PARTITION_BYTES") != null)
				builder._add(" BY ")._add(values.get("hirdb.COMPRESS_PARTITION_BYTES"));
		}
	}

	static void addAttributes(Column column, AbstractSqlBuilder<?> builder) {
		var values = column.getSpecifics();
		if ("R".equals(values.get("hirdb.RESERVED_COLUMN")))
			builder._add(" FOR RESERVED");
		if (values.get("hirdb.UPDATABLE") != null)
			builder._add("N".equals(values.get("hirdb.UPDATABLE")) ? " UPDATE ONLY FROM NULL" : " UPDATE");
	}

	static void addDefault(Column column, AbstractSqlBuilder<?> builder) {
		if (enabled(column, "DEFAULT_COLUMN"))
			builder._add(" WITH DEFAULT");
		if (enabled(column, "SYSTEM_GENERATED"))
			builder._add(" SYSTEM GENERATED");
	}
}
