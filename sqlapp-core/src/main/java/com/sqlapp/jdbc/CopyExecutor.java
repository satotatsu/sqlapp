package com.sqlapp.jdbc;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.sql.Connection;
import java.sql.SQLException;

import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Table;

/**
 * Native character-stream transfer (text/CSV/JSON, not binary). Connections and
 * streams belong to the caller and are never closed, committed or rolled back.
 * Failures propagate; warning details remain observable on the connection as
 * well as in a successful result.
 */
public interface CopyExecutor {
	CopyResult copyFrom(Connection connection, Table table, Reader input) throws SQLException, IOException;

	CopyResult copyTo(Connection connection, Table table, Writer output) throws SQLException, IOException;

	/**
	 * Advanced dialect-generated COPY FROM STDIN, including explicit error-handling
	 * options.
	 */
	CopyResult copyFrom(Connection connection, SqlOperation operation, Reader input) throws SQLException, IOException;

	/**
	 * Advanced dialect-generated COPY TO STDOUT, including output format options.
	 */
	CopyResult copyTo(Connection connection, SqlOperation operation, Writer output) throws SQLException, IOException;
}
