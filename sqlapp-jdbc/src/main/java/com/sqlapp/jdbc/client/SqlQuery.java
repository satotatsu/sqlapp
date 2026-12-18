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

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.jdbc.sql.count.CountSqlConversion;
import com.sqlapp.jdbc.sql.count.CountSqlConverter;
import com.sqlapp.jdbc.sql.count.UnsupportedCountSqlException;
import com.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Immutable, reusable read query definition.
 * <p>
 * Every terminal call ({@link #list()}, {@link #optional()}, {@link #single()},
 * {@link #stream()}, {@link #count()}) evaluates the template once with the
 * parameters frozen when the query was defined and creates fresh execution
 * state. Nothing is cached between calls: list never runs count and count never
 * reads the search rows. Separate calls are separate statements; use an
 * explicit transaction and suitable isolation when they must be consistent.
 * Sequential reuse is supported; concurrent use is not part of the contract.
 * </p>
 *
 * @param <T> row type
 */
public final class SqlQuery<T> {

	private final SqlappJdbcClient client;
	private final SqlSource source;
	private final SqlSource countSource;
	private final Map<String, Object> parameters;
	private final Integer fetchSize;
	private final Integer queryTimeout;
	private final StreamingMode streamingMode;
	private final ResultTypeMetadata metadata;
	private final RowMapper<T> rowMapper;
	private final Map<String, String> columnMappings;
	private final Set<String> excludedProperties;
	private final ConcurrentMap<Dialect, SqlNode> textNodes;

	SqlQuery(final SqlappJdbcClient client, final SqlSource source, final SqlSource countSource,
			final Map<String, Object> parameters, final Integer fetchSize, final Integer queryTimeout,
			final StreamingMode streamingMode, final ResultTypeMetadata metadata, final RowMapper<T> rowMapper,
			final Map<String, String> columnMappings, final Set<String> excludedProperties) {
		this(client, source, countSource, parameters, fetchSize, queryTimeout, streamingMode, metadata, rowMapper,
				columnMappings, excludedProperties, new ConcurrentHashMap<>());
	}

	private SqlQuery(final SqlappJdbcClient client, final SqlSource source, final SqlSource countSource,
			final Map<String, Object> parameters, final Integer fetchSize, final Integer queryTimeout,
			final StreamingMode streamingMode, final ResultTypeMetadata metadata, final RowMapper<T> rowMapper,
			final Map<String, String> columnMappings, final Set<String> excludedProperties,
			final ConcurrentMap<Dialect, SqlNode> textNodes) {
		this.client = client;
		this.source = source;
		this.countSource = countSource;
		this.parameters = parameters;
		this.fetchSize = fetchSize;
		this.queryTimeout = queryTimeout;
		this.streamingMode = streamingMode;
		this.metadata = metadata;
		this.rowMapper = rowMapper;
		this.columnMappings = columnMappings;
		this.excludedProperties = excludedProperties;
		this.textNodes = textNodes;
	}

	// ---- reads
	// -------------------------------------------------------------------

	/**
	 * Reads all rows. Returns an empty list for no rows; JDBC resources are closed
	 * before returning.
	 */
	public List<T> list() {
		return read(Integer.MAX_VALUE, (rows, more) -> rows);
	}

	/**
	 * Reads zero or one row.
	 *
	 * @throws IncorrectResultSizeException when more than one row is returned
	 */
	public Optional<T> optional() {
		return read(2, (rows, more) -> {
			if (rows.size() > 1) {
				throw new IncorrectResultSizeException("0 or 1", rows.size(), source.identity());
			}
			return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
		});
	}

	/**
	 * Reads exactly one row.
	 *
	 * @throws IncorrectResultSizeException for zero or more than one row
	 */
	public T single() {
		return read(2, (rows, more) -> {
			if (rows.size() != 1) {
				throw new IncorrectResultSizeException("exactly 1", rows.size(), source.identity());
			}
			return rows.get(0);
		});
	}

	@FunctionalInterface
	private interface RowsHandler<T, R> {
		R handle(List<T> rows, boolean more);
	}

	private <R> R read(final int maxRows, final RowsHandler<T, R> handler) {
		return client.withConnection(source.identity(), lease -> {
			final Dialect dialect = client.dialect(lease);
			try (EvaluatedSql evaluated = evaluate(source, dialect);
					PreparedStatement statement = evaluated.prepareQuery(lease.connection(), fetchSize, queryTimeout);
					ResultSet resultSet = statement.executeQuery()) {
				final RowMapper<T> mapper = mapper(resultSet);
				final List<T> rows = new ArrayList<>();
				int row = 0;
				while (row < maxRows && resultSet.next()) {
					rows.add(mapper.mapRow(resultSet, row++));
				}
				return handler.handle(rows, row >= maxRows);
			} catch (final IOException e) {
				throw new SqlappJdbcException("Cannot release evaluated bind resources", source.identity(), e);
			}
		});
	}

	/**
	 * Opens a lazily advancing, sequential and ordered stream over one query.
	 * <p>
	 * Always use try-with-resources: terminal operations do not close a Java
	 * stream, and short-circuiting or failures do not exhaust it. Close is
	 * idempotent and releases the result, statement, evaluated bind resources and,
	 * for an owned connection, ends the read scope with rollback and releases the
	 * connection. EOF and read/mapping failures release those resources
	 * automatically as well. A standalone data source client holds a dedicated
	 * connection with auto-commit disabled for the stream lifetime; a borrowed
	 * connection must already satisfy the driver's prerequisites and is never
	 * committed, rolled back or changed.
	 * </p>
	 * <p>
	 * Do not run another statement on the same connection while the stream is open.
	 * Parallel and cross-thread traversal are not supported.
	 * </p>
	 *
	 * @throws StreamingConfigurationException when known driver prerequisites are
	 *                                         not met; no SQL is executed
	 */
	public Stream<T> stream() {
		final String identity = source.identity();
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = client.connectionProvider().acquire();
		} catch (final SQLException e) {
			throw client.exceptionTranslator().apply(SqlappJdbcClient.translate("Cannot acquire a connection", e, identity));
		}
		final ResultCursor.Resources resources = new ResultCursor.Resources(lease);
		try {
			final Connection connection = lease.connection();
			final Dialect dialect = client.dialect(lease);
			final StreamingProfile profile = StreamingProfiles.resolve(connection,
					fetchSize != null ? fetchSize : SqlappJdbcClient.DEFAULT_STREAM_FETCH_SIZE, streamingMode,
					identity);
			if (lease.ownsTransaction()) {
				resources.beginOwnedReadScope();
			} else if (profile.requiresAutoCommitOff() && connection.getAutoCommit()) {
				throw new StreamingConfigurationException("The " + profile.driverName()
						+ " driver streams only with auto-commit disabled; the borrowed connection has auto-commit"
						+ " enabled. Start a transaction on the connection before opening the stream", identity);
			}
			resources.evaluated = evaluate(source, dialect);
			resources.statement = resources.evaluated.prepareQuery(connection, null, queryTimeout);
			StreamingProfiles.apply(profile, resources.statement);
			resources.resultSet = resources.statement.executeQuery();
			final RowMapper<T> mapper = mapper(resources.resultSet);
			final ResultCursor<T> cursor = new ResultCursor<>(resources, mapper, identity, profile,
					client.exceptionTranslator());
			return StreamSupport.stream(cursor, false).onClose(cursor::close);
		} catch (final Throwable failure) {
			resources.releaseAfter(failure);
			throw client.exceptionTranslator()
					.apply(SqlappJdbcClient.translate("Cannot open the stream", failure, identity));
		}
	}

	// ---- counts
	// ------------------------------------------------------------------

	/**
	 * Counts the rows of the evaluated search result with one count statement.
	 * <p>
	 * Uses the explicit count query when one was supplied; otherwise converts the
	 * search query structurally for the dialect. Explicit row limits are preserved,
	 * so the count describes the SQL as written. The row mapper is not invoked and
	 * no search rows are read.
	 * </p>
	 *
	 * @throws CountQueryException when automatic conversion is unsupported (before
	 *                             any SQL is executed) or the count result is not
	 *                             one exact non-negative long
	 */
	public long count() {
		final String identity = countIdentity();
		return client.withConnection(identity, lease -> {
			final Dialect dialect = client.dialect(lease);
			try (EvaluatedSql evaluated = evaluateCount(dialect, new ArrayList<>(), null);
					PreparedStatement statement = evaluated.prepareQuery(lease.connection(), null, queryTimeout);
					ResultSet resultSet = statement.executeQuery()) {
				return readCount(resultSet, identity);
			} catch (final IOException e) {
				throw new SqlappJdbcException("Cannot release evaluated bind resources", identity, e);
			}
		});
	}

	/**
	 * Returns a new query that counts with this complete count query instead of
	 * automatic conversion. It uses the same parameters; unused parameters are
	 * allowed and missing ones fail. List and stream keep the search SQL.
	 */
	public SqlQuery<T> countSql(final String countSql) {
		return withCountSource(SqlSource.text(countSql));
	}

	/**
	 * Returns a new query that counts with the complete count query stored in this
	 * resource.
	 */
	public SqlQuery<T> countSqlResource(final String resourcePath) {
		return withCountSource(SqlSource.resource(resourcePath));
	}

	private SqlQuery<T> withCountSource(final SqlSource count) {
		return new SqlQuery<>(client, source, count, parameters, fetchSize, queryTimeout, streamingMode, metadata,
				rowMapper, columnMappings, excludedProperties, textNodes);
	}

	/** Inspects the count SQL without executing it. Values are redacted. */
	public PreparedCountSql prepareCount() {
		return prepareCount(false);
	}

	/**
	 * Inspects the count SQL without executing it.
	 *
	 * @param includeValues true to include bind values as text
	 */
	public PreparedCountSql prepareCount(final boolean includeValues) {
		final String identity = countIdentity();
		final Dialect dialect = client.dialect();
		final List<String> diagnostics = new ArrayList<>();
		final CountSqlConversion[] conversion = new CountSqlConversion[1];
		try (EvaluatedSql evaluated = evaluateCount(dialect, diagnostics, conversion)) {
			final PreparedCountSql.Origin origin = countSource == null ? PreparedCountSql.Origin.AUTOMATIC
					: countSource.isResource() ? PreparedCountSql.Origin.EXPLICIT_RESOURCE
							: PreparedCountSql.Origin.EXPLICIT_TEXT;
			return new PreparedCountSql(identity, dialect.toString(), origin,
					conversion[0] == null ? null : conversion[0].strategy(), evaluated.sql(),
					evaluated.describeBinds(includeValues), diagnostics);
		} catch (final IOException e) {
			throw new SqlappJdbcException("Cannot release evaluated bind resources", identity, e);
		}
	}

	private String countIdentity() {
		return countSource == null ? source.identity() : countSource.identity();
	}

	private EvaluatedSql evaluateCount(final Dialect dialect, final List<String> diagnostics,
			final CountSqlConversion[] conversionHolder) {
		if (countSource != null) {
			diagnostics.add("Explicit count SQL from " + countSource.identity() + " takes precedence.");
			return evaluate(countSource, dialect);
		}
		final EvaluatedSql evaluated = evaluate(source, dialect);
		try {
			final CountSqlConversion conversion = CountSqlConverter.convert(evaluated.sql(),
					dialect.getCountSqlSyntax());
			evaluated.replaceSql(conversion.sql());
			diagnostics.add("Converted with " + conversion.strategy() + " for dialect " + dialect + ".");
			diagnostics.addAll(conversion.diagnostics());
			if (conversionHolder != null) {
				conversionHolder[0] = conversion;
			}
			return evaluated;
		} catch (final UnsupportedCountSqlException e) {
			closeQuietly(evaluated, e);
			throw new CountQueryException(
					e.getMessage() + " Dialect: " + dialect
							+ ". Use countSql(...) or countSqlResource(...) with a complete count query.",
					source.identity(), e.getStructure(), e);
		} catch (final RuntimeException e) {
			closeQuietly(evaluated, e);
			throw e;
		}
	}

	private static void closeQuietly(final EvaluatedSql evaluated, final Throwable primary) {
		try {
			evaluated.close();
		} catch (final IOException | RuntimeException e) {
			primary.addSuppressed(e);
		}
	}

	/**
	 * Requires exactly one row with one non-null, integral, non-negative value
	 * within long range.
	 */
	static long readCount(final ResultSet resultSet, final String identity) throws SQLException {
		if (resultSet.getMetaData().getColumnCount() != 1) {
			throw invalidCount("the count query must return exactly one column but returned "
					+ resultSet.getMetaData().getColumnCount(), identity);
		}
		if (!resultSet.next()) {
			throw invalidCount("the count query returned no row", identity);
		}
		final Object value = resultSet.getObject(1);
		if (value == null) {
			throw invalidCount("the count query returned NULL", identity);
		}
		final long count = exactLong(value, identity);
		if (count < 0) {
			throw invalidCount("the count query returned a negative value " + count, identity);
		}
		if (resultSet.next()) {
			throw invalidCount("the count query returned more than one row", identity);
		}
		return count;
	}

	private static long exactLong(final Object value, final String identity) {
		if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
			return ((Number) value).longValue();
		}
		try {
			if (value instanceof BigInteger) {
				return ((BigInteger) value).longValueExact();
			}
			if (value instanceof BigDecimal) {
				return ((BigDecimal) value).longValueExact();
			}
			if (value instanceof Double || value instanceof Float) {
				return new BigDecimal(value.toString()).longValueExact();
			}
		} catch (final ArithmeticException | NumberFormatException e) {
			throw invalidCount("the count value " + value + " is not an integral value within long range", identity);
		}
		throw invalidCount("the count value has non-numeric type " + value.getClass().getName(), identity);
	}

	private static CountQueryException invalidCount(final String message, final String identity) {
		return new CountQueryException("Invalid count result: " + message, identity, null, null);
	}

	// ---- preparation
	// -------------------------------------------------------------

	/** Evaluates the search template without executing it. Values are redacted. */
	public PreparedSql prepare() {
		return prepare(false);
	}

	/**
	 * Evaluates the search template without executing it.
	 *
	 * @param includeValues true to include bind values as text
	 */
	public PreparedSql prepare(final boolean includeValues) {
		final Dialect dialect = client.dialect();
		try (EvaluatedSql evaluated = evaluate(source, dialect)) {
			final List<String> diagnostics = new ArrayList<>();
			diagnostics.add("Template evaluation only; the server has not validated syntax or types.");
			if (metadata != null) {
				diagnostics.addAll(metadata.describe());
				if (!columnMappings.isEmpty()) {
					diagnostics.add("Explicit column mappings: " + new LinkedHashMap<>(columnMappings));
				}
				if (!excludedProperties.isEmpty()) {
					diagnostics.add("Excluded properties: " + excludedProperties);
				}
			} else if (rowMapper != null) {
				diagnostics.add("Custom RowMapper");
			}
			return new PreparedSql(source.identity(), dialect.toString(), evaluated.sql(),
					evaluated.describeBinds(includeValues), diagnostics);
		} catch (final IOException e) {
			throw new SqlappJdbcException("Cannot release evaluated bind resources", source.identity(), e);
		}
	}

	// ---- internal
	// ----------------------------------------------------------------

	private EvaluatedSql evaluate(final SqlSource sqlSource, final Dialect dialect) {
		final SqlNode node;
		if (sqlSource.isResource()) {
			node = client.resourceNode(sqlSource.resourcePath(), dialect);
		} else if (sqlSource == source) {
			node = textNodes.computeIfAbsent(dialect, d -> client.parse(sqlSource.text(), d, sqlSource.identity()));
		} else {
			node = client.parse(sqlSource.text(), dialect, sqlSource.identity());
		}
		return EvaluatedSql.evaluate(node, resolveParameters(), sqlSource.identity(), dialect);
	}

	private Map<String, Object> resolveParameters() {
		final Map<String, Object> values = new LinkedHashMap<>();
		parameters.forEach((name, value) -> {
			if (value instanceof SqlStatement.ParameterSupplier supplier) {
				values.put(name, supplier.supplier().get());
			} else {
				values.put(name, value);
			}
		});
		return values;
	}

	private RowMapper<T> mapper(final ResultSet resultSet) throws SQLException {
		if (rowMapper != null) {
			return rowMapper;
		}
		return ResultMappingPlan.create(metadata, resultSet.getMetaData(), columnMappings, excludedProperties,
				client.converters(), source.identity());
	}

	@Override
	public String toString() {
		return "SqlQuery[" + source.identity() + (countSource == null ? "" : ", count=" + countSource.identity()) + "]";
	}
}
