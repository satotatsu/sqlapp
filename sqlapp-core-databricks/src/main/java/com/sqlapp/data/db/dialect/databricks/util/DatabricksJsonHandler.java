/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.io.Serializable;
import java.sql.*;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/**
 * Canonical JSON preserves nested nulls and six-digit timestamp fractions in
 * UTC.
 */
public final class DatabricksJsonHandler implements JdbcTypeHandler, Serializable {
	private static final long serialVersionUID = 1L;
	private static final String OPTIONS = "map('mode','FAILFAST','ignoreNullFields','false','timeZone','UTC','timestampFormat',"
			+ literal("yyyy-MM-dd'T'HH:mm:ss.SSSSSSXXX") + ",'timestampNTZFormat',"
			+ literal("yyyy-MM-dd'T'HH:mm:ss.SSSSSS") + ")";

	@Override
	public boolean supportsOtherJdbcBinding() {
		return true;
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return rs.getString(index);
	}

	@Override
	public Object getObject(ResultSet rs, String name) throws SQLException {
		return rs.getString(name);
	}

	@Override
	public void setObject(PreparedStatement st, int index, Object value) throws SQLException {
		if (value == null)
			st.setNull(index, Types.VARCHAR);
		else if (value instanceof String text)
			st.setString(index, text);
		else
			throw new SQLException("Databricks nested values require canonical JSON text");
	}

	@Override
	public String readExpression(String expression, Column c) {
		validate(c);
		return "to_json(" + expression + ", " + OPTIONS + ")";
	}

	@Override
	public String writeExpression(String expression, Column c) {
		validate(c);
		return "from_json(" + expression + ", " + literal(c.getDataTypeName()) + ", " + OPTIONS + ")";
	}

	public static String literal(String text) {
		return "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'";
	}

	private static void validate(Column c) {
		DatabricksTypes.validate(c.getDataTypeName());
		if (!DatabricksTypes.json(c.getDataTypeName()))
			throw new IllegalArgumentException("No JSON codec for " + c.getDataTypeName());
	}
}
