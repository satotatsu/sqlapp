package com.sqlapp.data.db.dialect.postgres;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import com.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/**
 * Keeps ordinary VARCHAR binding unchanged while retaining the native database
 * identifier type.
 */
final class PostgresRegdatabaseJdbcTypeHandler extends DefaultJdbcTypeHandler {
	private static final long serialVersionUID = 1L;
	private final JdbcTypeHandler delegate;
	private final JdbcTypeHandler identifier = new PostgresObjectIdentifierJdbcTypeHandler("regdatabase");

	PostgresRegdatabaseJdbcTypeHandler(JdbcTypeHandler delegate) {
		super(java.sql.JDBCType.VARCHAR);
		this.delegate = delegate;
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return delegate.getObject(rs, index);
	}

	@Override
	public Object getObject(ResultSet rs, String label) throws SQLException {
		return delegate.getObject(rs, label);
	}

	@Override
	public Object getObject(ResultSet rs, int index, Column column) throws SQLException {
		return "regdatabase".equalsIgnoreCase(column.getDataTypeName()) ? identifier.getObject(rs, index, column)
				: delegate.getObject(rs, index, column);
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value) throws SQLException {
		delegate.setObject(statement, index, value);
	}

	@Override
	public void setObject(PreparedStatement statement, int index, Object value, Column column) throws SQLException {
		if ("regdatabase".equalsIgnoreCase(column.getDataTypeName()))
			identifier.setObject(statement, index, value, column);
		else
			delegate.setObject(statement, index, value, column);
	}
}
