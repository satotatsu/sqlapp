/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.util;

import java.io.Reader;
import java.io.StringReader;
import java.sql.Clob;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import com.sqlapp.data.converter.StringConverter;
import com.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;

/**
 * Binds text to an Oracle CLOB or NCLOB parameter as a character stream. The
 * generic handler binds a String with {@code setObject(value, Types.CLOB)},
 * which the Oracle 23.26 driver rejects with ORA-17004 (invalid column type).
 */
public class OracleTextLobHandler extends DefaultJdbcTypeHandler {

	private static final long serialVersionUID = 1L;

	private final boolean national;

	public OracleTextLobHandler(final boolean national) {
		super(national ? java.sql.JDBCType.NCLOB : java.sql.JDBCType.CLOB, new StringConverter());
		this.national = national;
	}

	@Override
	public void setObject(final PreparedStatement stmt, final int parameterIndex, final Object x)
			throws SQLException {
		if (x == null) {
			stmt.setNull(parameterIndex, national ? java.sql.Types.NCLOB : java.sql.Types.CLOB);
		} else if (national && x instanceof NClob value) {
			stmt.setNClob(parameterIndex, value);
		} else if (x instanceof Clob value) {
			stmt.setClob(parameterIndex, value);
		} else {
			final Reader reader;
			final long length;
			if (x instanceof Reader value) {
				reader = value;
				length = -1;
			} else {
				final String text = (String) this.statementConverter.convertObject(x);
				reader = new StringReader(text);
				length = text.length();
			}
			if (national) {
				if (length < 0) {
					stmt.setNCharacterStream(parameterIndex, reader);
				} else {
					stmt.setNCharacterStream(parameterIndex, reader, length);
				}
			} else if (length < 0) {
				stmt.setCharacterStream(parameterIndex, reader);
			} else {
				stmt.setCharacterStream(parameterIndex, reader, length);
			}
		}
	}
}
