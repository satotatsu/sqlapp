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

import java.util.Map;
import java.util.Set;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/** Native physical options shared by the strict CREATE generators. */
final class HiRDBPhysicalSupport {
	private HiRDBPhysicalSupport() {
	}

	static boolean fixed(Table table) {
		return "F".equals(table.getSpecifics().get("hirdb.FIX_TABLE"));
	}

	static int percentage(String value, int maximum, String property) {
		try {
			if (!value.matches("[0-9]+"))
				throw new NumberFormatException();
			int number = Integer.parseInt(value);
			if (number < 0 || number > maximum)
				throw new NumberFormatException();
			return number;
		} catch (NumberFormatException ex) {
			throw new IllegalArgumentException(property + " must be 0.." + maximum + ": " + value, ex);
		}
	}

	static void validateTable(Table table) {
		var values = table.getSpecifics();
		String insertOnly = values.get("hirdb.INSERT_ONLY");
		if (insertOnly != null && !Set.of("Y", "N").contains(insertOnly))
			throw new IllegalArgumentException("INSERT_ONLY must be Y or N");
		String period = values.get("hirdb.DELETE_PROHIBIT_TERM"), unit = values.get("hirdb.DELETE_PROHIBIT_TERM_TYPE"),
				history = values.get("hirdb.SYSGEN_COLUMN_NAME");
		if (period != null || unit != null || history != null) {
			if (!"Y".equals(insertOnly) || period == null || unit == null || history == null
					|| !Set.of("I", "Y", "M", "D").contains(unit))
				throw new IllegalArgumentException(
						"Retention requires INSERT_ONLY=Y, DELETE_PROHIBIT_TERM/TYPE=I,Y,M,D and SYSGEN_COLUMN_NAME");
			var date = table.getColumns().get(history);
			if (date == null || date.getDataType() != DataType.DATE
					|| !"Y".equals(date.getSpecifics().get("hirdb.SYSTEM_GENERATED")))
				throw new IllegalArgumentException("Retention history must resolve to a SYSTEM GENERATED DATE column");
			if ("I".equals(unit)) {
				var packed = new java.math.BigDecimal(period.strip());
				var codec = new com.sqlapp.data.db.dialect.hirdb.HiRDBIntervalJdbcTypeHandler(
						DataType.INTERVAL_YEAR_TO_DAY);
				if (packed.signum() <= 0)
					throw new IllegalArgumentException("Retention interval must be positive");
				codec.encode(packed);
			} else if (!period.strip().matches("[0-9]+") || Long.parseLong(period.strip()) < 1
					|| Long.parseLong(period.strip()) > Integer.MAX_VALUE)
				throw new IllegalArgumentException("Retention count must be a positive native integer");
		}
		String without = values.get("hirdb.WITHOUT_ROLLBACK");
		if (without != null && !Set.of("Y", "N").contains(without))
			throw new IllegalArgumentException("WITHOUT_ROLLBACK must be Y or N");
		if ("Y".equals(without) && (table.getTableType() == Table.TableType.Temporary || !fixed(table)
				|| "S".equals(values.get("hirdb.SHARED")) || "P".equals(values.get("hirdb.ENQ_RESOURCE_SIZE"))
				|| "Y".equals(insertOnly)))
			throw new IllegalArgumentException(
					"WITHOUT ROLLBACK requires a non-SHARE FIX table with row locking and no INSERT ONLY");
		if ("Y".equals(insertOnly) && (table.getTableType() == Table.TableType.Temporary
				|| table.getConstraints().stream()
						.anyMatch(c -> !(c instanceof com.sqlapp.data.schemas.UniqueConstraint))
				|| table.getColumns().stream().allMatch(c -> c.getSpecifics().containsKey("hirdb.UPDATABLE"))
				|| table.getColumns().stream().anyMatch(c -> c.getSpecifics().containsKey("hirdb.RESERVED_COLUMN"))))
			throw new IllegalArgumentException(
					"INSERT ONLY requires a permanent table, immutable column and no reserved/CHECK/FK columns");
		String shared = values.get("hirdb.SHARED");
		if (shared != null && !"S".equals(shared))
			throw new IllegalArgumentException("hirdb.SHARED must be S");
		if (shared != null && (!fixed(table) || table.getTableType() == Table.TableType.Temporary))
			throw new IllegalArgumentException("HiRDB SHARE requires a permanent FIX table");
		String fixed = values.get("hirdb.FIX_TABLE");
		if (fixed != null && !Set.of("F", "N").contains(fixed))
			throw new IllegalArgumentException("hirdb.FIX_TABLE must be F or N");
		String free = values.get("hirdb.FREE_AREA"), pages = values.get("hirdb.FREE_PAGE");
		if ((free == null) != (pages == null))
			throw new IllegalArgumentException("Specify both hirdb.FREE_AREA and hirdb.FREE_PAGE for table PCTFREE");
		if (free != null) {
			percentage(free, 99, "hirdb.FREE_AREA");
			percentage(pages, 50, "hirdb.FREE_PAGE");
		}
		String lock = values.get("hirdb.ENQ_RESOURCE_SIZE");
		if (lock != null && !Set.of("P", "R").contains(lock))
			throw new IllegalArgumentException("hirdb.ENQ_RESOURCE_SIZE must be P or R");
		if (lock != null && table.getTableType() == Table.TableType.Temporary)
			throw new UnsupportedOperationException("HiRDB ignores lock granularity on temporary tables");
		if (table.isCompression()) {
			if (!"SUPPRESS DECIMAL".equals(table.getCompressionType()) || fixed(table))
				throw new UnsupportedOperationException("HiRDB supports SUPPRESS DECIMAL only on non-FIX tables");
		} else if (table.getCompressionType() != null) {
			throw new IllegalArgumentException("HiRDB compressionType requires compression=true");
		}
		if (fixed(table))
			for (var column : table.getColumns()) {
				if (!column.isNotNull())
					throw new IllegalArgumentException(
							"HiRDB FIX columns must explicitly be NOT NULL: " + column.getName());
				if (column.getArrayDimension() > 0 || Set.of(DataType.VARCHAR, DataType.NVARCHAR, DataType.BINARY,
						DataType.VARBINARY, DataType.BLOB, DataType.SQLXML, DataType.OTHER, DataType.STRUCT)
						.contains(column.getDataType()))
					throw new UnsupportedOperationException("Unsupported HiRDB FIX column: " + column.getName());
			}
	}

	static void addTableOptions(Table table, AbstractSqlBuilder<?> builder) {
		var values = table.getSpecifics();
		if (values.get("hirdb.FREE_AREA") != null)
			builder._add(" PCTFREE=(")._add(values.get("hirdb.FREE_AREA"))._add(",")._add(values.get("hirdb.FREE_PAGE"))
					._add(")");
		if (values.get("hirdb.ENQ_RESOURCE_SIZE") != null)
			builder._add("P".equals(values.get("hirdb.ENQ_RESOURCE_SIZE")) ? " LOCK PAGE" : " LOCK ROW");
		if (table.isCompression())
			builder._add(" SUPPRESS DECIMAL");
		if ("Y".equals(values.get("hirdb.WITHOUT_ROLLBACK")))
			builder._add(" WITHOUT ROLLBACK");
		if ("Y".equals(values.get("hirdb.INSERT_ONLY"))) {
			builder._add(" INSERT ONLY");
			if (values.get("hirdb.DELETE_PROHIBIT_TERM") != null) {
				String type = values.get("hirdb.DELETE_PROHIBIT_TERM_TYPE"),
						period = values.get("hirdb.DELETE_PROHIBIT_TERM").strip();
				builder._add(" WHILE ");
				if ("I".equals(type))
					builder._add(new com.sqlapp.data.db.dialect.hirdb.HiRDBIntervalJdbcTypeHandler(
							DataType.INTERVAL_YEAR_TO_DAY).literal(new java.math.BigDecimal(period)));
				else
					builder._add(period)._add(switch (type) {
					case "Y" -> " YEAR";
					case "M" -> " MONTH";
					default -> " DAY";
					});
				builder._add(" BY ").name(values.get("hirdb.SYSGEN_COLUMN_NAME"));
			}
		}
	}

	static void validateIndex(Map<String, String> values) {
		if (values.get("hirdb.FREE_AREA") != null)
			percentage(values.get("hirdb.FREE_AREA"), 99, "hirdb.FREE_AREA");
		if (values.get("hirdb.SPLIT_OPT") != null && !"U".equals(values.get("hirdb.SPLIT_OPT")))
			throw new IllegalArgumentException("hirdb.SPLIT_OPT must be U (UNBALANCED SPLIT)");
	}

	static void addIndexOptions(Map<String, String> values, AbstractSqlBuilder<?> builder) {
		if (values.get("hirdb.FREE_AREA") != null)
			builder._add(" PCTFREE=")._add(values.get("hirdb.FREE_AREA"));
		if (values.get("hirdb.SPLIT_OPT") != null)
			builder._add(" UNBALANCED SPLIT");
	}
}
