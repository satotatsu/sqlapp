/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import java.io.Closeable;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.jdbc.sql.BindParameter;
import com.sqlapp.jdbc.sql.BindParameterHolder;
import com.sqlapp.jdbc.sql.JdbcHandlerUtils;
import com.sqlapp.jdbc.sql.SqlParameterCollection;
import com.sqlapp.jdbc.sql.node.SqlNode;

/**
 * One evaluation of a template for one terminal call. Owns evaluated bind
 * resources until closed.
 */
final class EvaluatedSql implements AutoCloseable {

	private final String sourceIdentity;
	private final Dialect dialect;
	private final SqlParameterCollection parameters;
	/** Streams and readers that parameter suppliers created for this call. */
	private final List<Closeable> supplied;
	private String sql;

	private EvaluatedSql(final String sourceIdentity, final Dialect dialect, final SqlParameterCollection parameters,
			final List<Closeable> supplied) {
		this.supplied = supplied;
		this.sourceIdentity = sourceIdentity;
		this.dialect = dialect;
		this.parameters = parameters;
		this.sql = parameters.getSql();
	}

	/**
	 * Calls the parameter suppliers and evaluates the template. A resource that a
	 * supplier creates belongs to the result, or is closed here on failure, even
	 * when the template does not use it.
	 */
	static EvaluatedSql evaluate(final SqlNode node, final Map<String, Object> parameters, final String sourceIdentity,
			final Dialect dialect) {
		final List<Closeable> supplied = new ArrayList<>();
		try {
			final Map<String, Object> values = new LinkedHashMap<>();
			parameters.forEach((name, value) -> {
				if (value instanceof final SqlStatement.ParameterSupplier supplier) {
					final Object created = supplier.supplier().get();
					if (created instanceof final Closeable closeable) {
						supplied.add(closeable);
					}
					values.put(name, created);
				} else {
					values.put(name, value);
				}
			});
			return evaluate(node, values, supplied, sourceIdentity, dialect);
		} catch (final RuntimeException | Error e) {
			final IOException cleanup = closeAll(supplied);
			if (cleanup != null) {
				e.addSuppressed(cleanup);
			}
			throw e;
		}
	}

	private static EvaluatedSql evaluate(final SqlNode node, final Map<String, Object> values,
			final List<Closeable> supplied, final String sourceIdentity, final Dialect dialect) {
		final TrackingParametersContext context = new TrackingParametersContext();
		context.putAll(values);
		final SqlParameterCollection parameters;
		try {
			parameters = node.eval(context);
		} catch (final RuntimeException e) {
			throw new SqlTemplateException("Cannot evaluate the SQL template: " + e.getMessage(), sourceIdentity, e);
		}
		if (!context.getMissing().isEmpty()) {
			final List<String> missing = List.copyOf(context.getMissing());
			throw new SqlTemplateException(
					"Missing SQL parameter(s) " + missing + "; supply them with param(name, value) (null is allowed)",
					sourceIdentity, missing);
		}
		return new EvaluatedSql(sourceIdentity, dialect, parameters, supplied);
	}

	private static IOException closeAll(final List<Closeable> resources) {
		IOException failure = null;
		for (final Closeable resource : resources) {
			try {
				resource.close();
			} catch (final IOException | RuntimeException e) {
				if (failure == null) {
					failure = e instanceof final IOException io ? io : new IOException(e);
				} else {
					failure.addSuppressed(e);
				}
			}
		}
		return failure;
	}

	String sourceIdentity() {
		return sourceIdentity;
	}

	Dialect dialect() {
		return dialect;
	}

	String sql() {
		return sql;
	}

	void replaceSql(final String replacement) {
		this.sql = replacement;
		parameters.setSql(new StringBuilder(replacement));
	}

	List<BindParameter> flatBinds() {
		final List<BindParameter> result = new ArrayList<>();
		for (final BindParameterHolder holder : parameters.getBindParameters()) {
			holder.stream().forEach(result::add);
		}
		return result;
	}

	List<PreparedBind> describeBinds(final boolean includeValues) {
		final List<PreparedBind> result = new ArrayList<>();
		int ordinal = 1;
		for (final BindParameter bind : flatBinds()) {
			result.add(new PreparedBind(ordinal++, bind.getName(),
					bind.getDataType() == null ? null : bind.getDataType().name(),
					includeValues ? String.valueOf(bind.getValue()) : PreparedBind.REDACTED));
		}
		return result;
	}

	/**
	 * Prepares a forward-only, read-only statement and binds parameters.
	 */
	PreparedStatement prepareQuery(final Connection connection, final Integer fetchSize, final Integer queryTimeout)
			throws SQLException {
		final PreparedStatement statement = connection.prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY,
				ResultSet.CONCUR_READ_ONLY);
		try {
			if (fetchSize != null) {
				statement.setFetchSize(fetchSize);
			}
			if (queryTimeout != null) {
				statement.setQueryTimeout(queryTimeout);
			}
			JdbcHandlerUtils.setBind(statement, dialect, parameters);
			return statement;
		} catch (SQLException | RuntimeException | Error e) {
			try {
				statement.close();
			} catch (final SQLException suppressed) {
				e.addSuppressed(suppressed);
			}
			throw e;
		}
	}

	@Override
	public void close() throws IOException {
		final IOException failure = closeAll(supplied);
		if (failure != null) {
			throw failure;
		}
	}
}
