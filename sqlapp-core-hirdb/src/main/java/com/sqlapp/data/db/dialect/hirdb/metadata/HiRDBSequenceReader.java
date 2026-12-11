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
import java.math.BigInteger;
import java.util.*;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.SequenceReader;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Reads sequence definitions only; SQL_SEQUENCES has no current/next value
 * column.
 */
public class HiRDBSequenceReader extends SequenceReader {
	/**
	 * Creates the reader.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBSequenceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Sequence> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Sequence> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("sequences.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema = getString(rs, "SEQUENCE_SCHEMA"), name = getString(rs, "SEQUENCE_NAME");
				if (getReaderOptions().isExcludeSystemObjects() && "MASTER".equals(schema))
					return;
				Sequence sequence = new Sequence(name);
				sequence.setSchemaName(schema);
				String type = getString(rs, "DATA_TYPE");
				if ("INTEGER".equals(type))
					sequence.setDataType(DataType.INT);
				else if ("SMALLINT".equals(type))
					sequence.setDataType(DataType.SMALLINT);
				else if ("DECIMAL".equals(type)) {
					String length = getString(rs, "DATA_LENGTH");
					if (length != null && length.startsWith("(") && length.endsWith(")"))
						length = length.substring(1, length.length() - 1).strip();
					if (length == null || !length.strip().matches("[0-9]{1,2}(?:\\s*,\\s*0)?"))
						throw new SQLException("Cannot resolve HiRDB sequence DECIMAL precision: " + length);
					int precision = Integer.parseInt(length.strip().split(",")[0].strip());
					if (precision < 1 || precision > 38)
						throw new SQLException("Invalid HiRDB sequence DECIMAL precision: " + precision);
					sequence.setDataType(DataType.DECIMAL).setPrecision(precision).setScale(0);
				} else
					throw new SQLException("Unsupported HiRDB sequence type: " + type);
				sequence.setStartValue(number(getString(rs, "START_VALUE"), ""));
				sequence.setIncrementBy(number(getString(rs, "INCREMENT"), ""));
				sequence.setMaxValue(number(getString(rs, "MAXIMUM_VALUE"), "NO MAXVALUE"));
				sequence.setMinValue(number(getString(rs, "MINIMUM_VALUE"), "NO MINVALUE"));
				String cycle = getString(rs, "CYCLE_OPTION");
				if (!"Y".equals(cycle) && !"N".equals(cycle))
					throw new SQLException("Unknown HiRDB sequence CYCLE_OPTION: " + cycle);
				sequence.setCycle("Y".equals(cycle));
				for (String field : List.of("PUBLIC_USAGE", "RDAREA_NAME", "LOGINTERVAL")) {
					String value = getString(rs, field);
					if (value != null)
						sequence.getSpecifics().put("hirdb." + field, value);
				}
				result.add(sequence);
			}
		});
		return result;
	}

	private static BigInteger number(String value, String absent) throws SQLException {
		if (value == null || value.isBlank() || value.strip().equals(absent))
			return null;
		try {
			return new BigInteger(value.strip());
		} catch (NumberFormatException ex) {
			throw new SQLException("Invalid HiRDB sequence number: " + value, ex);
		}
	}
}
