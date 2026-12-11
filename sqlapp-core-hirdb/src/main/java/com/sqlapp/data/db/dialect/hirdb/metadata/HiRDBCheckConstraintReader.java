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

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.hirdb.HiRDB;
import com.sqlapp.data.db.metadata.CheckConstraintReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads all requested binary CHECK expressions in one query using an explicit
 * encoding.
 */
public class HiRDBCheckConstraintReader extends CheckConstraintReader {
	/**
	 * Creates the CHECK reader.
	 * 
	 * @param dialect configured HiRDB dialect
	 */
	public HiRDBCheckConstraintReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<CheckConstraint> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		List<CheckConstraint> result = new ArrayList<>();
		var identities = new HashSet<List<String>>();
		execute(connection, getSqlNodeCache().getString("checks.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema = getString(rs, "TABLE_SCHEMA"), table = getString(rs, "TABLE_NAME"),
						name = getString(rs, "CONSTRAINT_NAME");
				if (!identities.add(List.of(schema, table, name)))
					throw new SQLException("Duplicate HiRDB CHECK metadata: " + schema + "." + name);
				var charset = ((HiRDB) getDialect()).getMetadataCharset();
				if (charset == null)
					throw new SQLException("Set " + HiRDB.METADATA_CHARSET_OPTION
							+ " to the encoding of SQL_CHECKS.CHK_SOURCE for " + schema + "." + name);
				byte[] bytes = rs.getBytes("CHK_SOURCE");
				int length = rs.getInt("CHK_SOURCE_LEN");
				if (bytes == null || length <= 0 || bytes.length != length)
					throw new SQLException("HiRDB CHECK source length mismatch: " + schema + "." + name);
				String expression;
				try {
					expression = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
							.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
				} catch (CharacterCodingException ex) {
					throw new SQLException(
							"Cannot decode HiRDB CHECK source with " + charset.name() + ": " + schema + "." + name, ex);
				}
				if (expression.isBlank() || expression.indexOf('\0') >= 0)
					throw new SQLException("Invalid HiRDB CHECK source: " + schema + "." + name);
				CheckConstraint key = new CheckConstraint(name, expression);
				key.setSchemaName(schema);
				key.setTableName(table);
				if ("C".equals(getString(rs, "CHECK_PEND2")))
					key.getSpecifics().put("hirdb.CHECK_PEND2", "C");
				result.add(key);
			}
		});
		return result;
	}
}
