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

final class HiRDBSqlSupport {
	private HiRDBSqlSupport() {
	}

	static void validateColumn(Column column) {
		validateColumn(column, true);
	}

	static void validateType(Column column) {
		validateColumn(column, false);
	}

	private static void validateColumn(Column column, boolean storage) {
		if (column.getDataType() == null)
			throw new IllegalArgumentException("HiRDB column requires a data type: " + column.getName());
		if (column.isIdentity() || column.getFormula() != null)
			throw new UnsupportedOperationException(
					"HiRDB identity and generated columns are not implemented: " + column.getName());
		if (column.getArrayDimension() != 0) {
			if (column.getArrayDimension() != 1 || column.getArrayDimensionLowerBound() != 1
					|| column.getArrayDimensionUpperBound() < 2 || column.getArrayDimensionUpperBound() > 30000)
				throw new IllegalArgumentException(
						"HiRDB arrays require one dimension with inclusive bounds 1..N, N=2..30000");
			if (java.util.Set
					.of(DataType.BLOB, DataType.BINARY, DataType.VARBINARY, DataType.SQLXML, DataType.OTHER,
							DataType.STRUCT)
					.contains(column.getDataType()) || column.isNotNull() || column.getDefaultValue() != null
					|| column.getCheckConstraint() != null)
				throw new UnsupportedOperationException(
						"HiRDB arrays cannot use LOB/binary/abstract types or scalar column constraints/defaults");
		}
		if (storage)
			HiRDBColumnSupport.validate(column);
		if (column.getCharacterSet()!=null && (!Set.of(DataType.CHAR,DataType.VARCHAR).contains(column.getDataType())
                || column.getDataTypeName()!=null && column.getDataTypeName().matches("M(?:VAR)?CHAR")
                || !Set.of("EBCDIK","UTF16").contains(column.getCharacterSet())
                || !"MASTER".equals(column.getSpecifics().getOrDefault("hirdb.CHARSET_SCHEMA","MASTER"))))
            throw new IllegalArgumentException("HiRDB CHARACTER SET requires CHAR/VARCHAR and MASTER.EBCDIK or MASTER.UTF16");
        if (column.getCollation() != null)
			throw new UnsupportedOperationException(
					"HiRDB character set/collation generation is not implemented: " + column.getName());
		if (column.getOnUpdate() != null)
			throw new UnsupportedOperationException(
					"HiRDB column ON UPDATE generation is not implemented: " + column.getName());
		if (column.getTypeStructure() != null || column.getDomain() != null || column.getCharacterSemantics() != null)
			throw new UnsupportedOperationException(
					"HiRDB structured/domain/character-semantics columns are not implemented: " + column.getName());
		DataType type = column.getDataType();
		if ((type == DataType.OTHER || type == DataType.STRUCT)
				&& (column.getLength() != null || column.getScale() != null || column.isNotNull()))
			throw new IllegalArgumentException("HiRDB abstract columns cannot specify length, scale or NOT NULL");
		if ((type == DataType.OTHER || type == DataType.STRUCT) && (column.getSpecifics().get("hirdb.UDT_OWNER") == null
				|| column.getSpecifics().get("hirdb.UDT_NAME") == null))
			throw new IllegalArgumentException("HiRDB OTHER requires a qualified UDT identity");
		Long length = column.getLength();
		if (type == DataType.SQLXML && (length != null || column.getScale() != null))
			throw new IllegalArgumentException("HiRDB XML is an abstract type without length/scale");
		if ((type == DataType.INTERVAL_YEAR_TO_DAY || type == DataType.INTERVAL_HOUR_TO_SECOND)
				&& (length != null || column.getScale() != null))
			throw new IllegalArgumentException("HiRDB intervals have fixed precision; omit length and scale");
		if ((type == DataType.VARCHAR || type == DataType.NVARCHAR) && length == null)
			throw new IllegalArgumentException(
					"HiRDB variable character column requires a length: " + column.getName());
		long max = switch (type) {
		case CHAR -> 30000;
		case VARCHAR -> 32000;
		case NCHAR -> 15000;
		case NVARCHAR -> 16000;
		case BINARY, VARBINARY, BLOB -> Integer.MAX_VALUE;
		case DECIMAL, NUMERIC -> 38;
		case TIMESTAMP -> 6;
		case SMALLINT, INT, REAL, DOUBLE, FLOAT, DATE, TIME, SQLXML, OTHER, STRUCT, INTERVAL_YEAR_TO_DAY,
				INTERVAL_HOUR_TO_SECOND ->
			-1;
		default -> throw new UnsupportedOperationException("Unsupported HiRDB column type: " + type);
		};
		if (length != null && max > 0 && (length < (type == DataType.TIMESTAMP ? 0 : 1) || length > max))
			throw new IllegalArgumentException(
					"HiRDB type length/precision out of range: " + column.getName() + "=" + length);
		if (type == DataType.TIMESTAMP && length != null && length % 2 != 0)
			throw new IllegalArgumentException("HiRDB TIMESTAMP precision must be 0, 2, 4 or 6: " + column.getName());
		if (type == DataType.TIME && length != null && length != 0)
			throw new IllegalArgumentException("HiRDB TIME has no fractional seconds: " + column.getName());
		if ((type == DataType.DECIMAL || type == DataType.NUMERIC) && column.getScale() != null
				&& (column.getScale() < 0 || column.getScale() > (length == null ? 15 : length)))
			throw new IllegalArgumentException("HiRDB decimal scale exceeds precision: " + column.getName());
	}

	static void addType(Column column, AbstractSqlBuilder<?> builder) {
		DataType type = column.getDataType();
		if (type == DataType.OTHER || type == DataType.STRUCT) {
			builder.name(column.getSpecifics().get("hirdb.UDT_OWNER"))._add(".")
					.name(column.getSpecifics().get("hirdb.UDT_NAME"));
		} else if (type == DataType.SQLXML) {
			builder._add("MASTER.XML");
		} else if (type == DataType.INTERVAL_YEAR_TO_DAY || type == DataType.INTERVAL_HOUR_TO_SECOND) {
			builder._add(type == DataType.INTERVAL_YEAR_TO_DAY ? "INTERVAL YEAR TO DAY" : "INTERVAL HOUR TO SECOND");
		} else if ("MCHAR".equals(column.getDataTypeName()) || "MVARCHAR".equals(column.getDataTypeName())) {
			builder._add(column.getDataTypeName())._add("(")
					._add(String.valueOf(column.getLength() == null ? 1 : column.getLength()))._add(")");
		} else if (type == DataType.TIME || type == DataType.FLOAT || type == DataType.DOUBLE) {
			builder._add(type == DataType.TIME ? "TIME" : "FLOAT");
		} else if (type == DataType.BLOB) {
			builder._add("BLOB");
			if (column.getLength() != null)
				builder._add("(")._add(column.getLength().toString())._add(")");
		} else if (type == DataType.BINARY || type == DataType.VARBINARY) {
			if (column.getLength() == null)
				throw new IllegalArgumentException("HiRDB BINARY requires a length: " + column.getName());
			builder._add("BINARY(")._add(column.getLength().toString())._add(")");
		} else {
			builder.typeDefinition(type, column.getDataTypeName(), column.getLength(), column.getScale());
		}
		if (column.getCharacterSet()!=null) builder._add(" CHARACTER SET MASTER.").name(column.getCharacterSet());
        if (column.getArrayDimension() == 1)
			builder._add(" ARRAY[")._add(Integer.toString(column.getArrayDimensionUpperBound()))._add("]");
	}
}
