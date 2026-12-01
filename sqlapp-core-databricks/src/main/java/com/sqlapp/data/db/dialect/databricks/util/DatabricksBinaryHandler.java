/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.io.Serializable;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.HexFormat;

import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/**
 * Transfers binary values as hex because the Statement API rejects BINARY
 * parameters.
 */
public final class DatabricksBinaryHandler implements JdbcTypeHandler, Serializable {
	private static final long serialVersionUID = 1L;

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		String value = rs.getString(index);
		return value == null ? null : HexFormat.of().parseHex(value);
	}

	@Override
	public Object getObject(ResultSet rs, String name) throws SQLException {
		String value = rs.getString(name);
		return value == null ? null : HexFormat.of().parseHex(value);
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value) throws SQLException {
		if (value == null) {
			statement.setNull(index, Types.VARCHAR);
		} else if (value instanceof byte[] bytes) {
			statement.setString(index, HexFormat.of().formatHex(bytes));
		} else {
			throw new SQLException("Databricks BINARY values require byte[]");
		}
	}

	@Override
	public String readExpression(String expression, Column column) {
		return "hex(" + expression + ")";
	}

	@Override
	public String writeExpression(String expression, Column column) {
		return "unhex(" + expression + ")";
	}
}
