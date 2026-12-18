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

import java.io.InputStream;
import java.io.Reader;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Execution-local builder of SQL, parameters and fetch options. Not
 * thread-safe. {@link #query(Class)} freezes the current state into an
 * immutable, reusable {@link SqlQuery}; later builder changes do not affect it.
 */
public final class SqlStatement {

	private final SqlappJdbcClient client;
	private final SqlSource source;
	private final Map<String, Object> parameters = new LinkedHashMap<>();
	private final Map<String, String> columnMappings = new LinkedHashMap<>();
	private final Set<String> excludedProperties = new LinkedHashSet<>();
	private Integer fetchSize;
	private Integer queryTimeout;
	private StreamingMode streamingMode = StreamingMode.DEFAULT;

	SqlStatement(final SqlappJdbcClient client, final SqlSource source) {
		this.client = client;
		this.source = source;
	}

	/**
	 * Sets a bind parameter. Null is a supplied value. Collections, maps and
	 * arrays are copied when the query is defined. Input streams and readers are
	 * not replayable: supply them with {@link #paramSupplier(String, Supplier)}.
	 */
	public SqlStatement param(final String name, final Object value) {
		Objects.requireNonNull(name, "name");
		if (value instanceof InputStream || value instanceof Reader) {
			throw new IllegalArgumentException("Parameter '" + name + "' is a " + value.getClass().getSimpleName()
					+ ", which can be consumed only once; use paramSupplier(name, supplier) to create a fresh"
					+ " stream for each execution");
		}
		if (value instanceof Supplier) {
			throw new IllegalArgumentException(
					"Parameter '" + name + "' is a Supplier; use paramSupplier(name, supplier) to evaluate it per call");
		}
		parameters.put(name, value);
		return this;
	}

	/** Sets several bind parameters; see {@link #param(String, Object)}. */
	public SqlStatement params(final Map<String, ?> values) {
		Objects.requireNonNull(values, "values");
		values.forEach(this::param);
		return this;
	}

	/**
	 * Sets a parameter evaluated once per terminal call, for example a fresh
	 * input stream or a time-dependent value.
	 */
	public SqlStatement paramSupplier(final String name, final Supplier<?> supplier) {
		Objects.requireNonNull(name, "name");
		parameters.put(name, new ParameterSupplier(Objects.requireNonNull(supplier, "supplier")));
		return this;
	}

	/**
	 * Driver fetch hint in rows; a hint, not a row limit. Streaming defaults to
	 * {@value SqlappJdbcClient#DEFAULT_STREAM_FETCH_SIZE}; other reads use the
	 * driver default unless set.
	 */
	public SqlStatement fetchSize(final int rows) {
		if (rows <= 0) {
			throw new IllegalArgumentException("fetchSize must be positive: " + rows
					+ ". Driver-specific sentinels are selected with streamingMode(...)");
		}
		this.fetchSize = rows;
		return this;
	}

	/** JDBC query timeout in seconds. */
	public SqlStatement queryTimeout(final int seconds) {
		if (seconds < 0) {
			throw new IllegalArgumentException("queryTimeout must not be negative: " + seconds);
		}
		this.queryTimeout = seconds;
		return this;
	}

	/** Driver retrieval mode for {@link SqlQuery#stream()}. */
	public SqlStatement streamingMode(final StreamingMode mode) {
		this.streamingMode = Objects.requireNonNull(mode, "mode");
		return this;
	}

	/**
	 * Maps a result column label to a property or record component explicitly.
	 * Explicit mappings take precedence over naming conventions.
	 */
	public SqlStatement mapColumn(final String columnLabel, final String propertyName) {
		columnMappings.put(Objects.requireNonNull(columnLabel, "columnLabel"),
				Objects.requireNonNull(propertyName, "propertyName"));
		return this;
	}

	/**
	 * Excludes a writable property from result mapping, so it needs no column.
	 * Record components cannot be excluded.
	 */
	public SqlStatement excludeProperty(final String propertyName) {
		excludedProperties.add(Objects.requireNonNull(propertyName, "propertyName"));
		return this;
	}

	/**
	 * Freezes a reusable query that maps rows to {@code type}: a scalar type
	 * (single column), a record, or a class with a no-argument constructor.
	 */
	public <T> SqlQuery<T> query(final Class<T> type) {
		Objects.requireNonNull(type, "type");
		final ResultTypeMetadata metadata = client.metadata(type);
		return new SqlQuery<>(client, source, null, snapshot(), fetchSize, queryTimeout, streamingMode, metadata,
				null, Map.copyOf(columnMappings), Set.copyOf(excludedProperties));
	}

	/** Freezes a reusable query that maps rows with a custom mapper. */
	public <T> SqlQuery<T> query(final RowMapper<T> mapper) {
		Objects.requireNonNull(mapper, "mapper");
		if (!columnMappings.isEmpty() || !excludedProperties.isEmpty()) {
			throw new IllegalStateException("mapColumn/excludeProperty do not apply to a custom RowMapper");
		}
		return new SqlQuery<>(client, source, null, snapshot(), fetchSize, queryTimeout, streamingMode, null,
				mapper, Map.of(), Set.of());
	}

	/**
	 * Evaluates the template without executing it. Values are redacted.
	 */
	public PreparedSql prepare() {
		return prepare(false);
	}

	/**
	 * Evaluates the template without executing it.
	 *
	 * @param includeValues true to include bind values as text
	 */
	public PreparedSql prepare(final boolean includeValues) {
		return new SqlQuery<Object>(client, source, null, snapshot(), fetchSize, queryTimeout, streamingMode, null,
				(rs, row) -> null, Map.of(), Set.of()).prepare(includeValues);
	}

	private Map<String, Object> snapshot() {
		final Map<String, Object> copy = new LinkedHashMap<>();
		parameters.forEach((name, value) -> copy.put(name, copyValue(value)));
		return Collections.unmodifiableMap(copy);
	}

	static Object copyValue(final Object value) {
		if (value instanceof List<?> list) {
			return Collections.unmodifiableList(new ArrayList<>(list));
		}
		if (value instanceof Set<?> set) {
			return Collections.unmodifiableSet(new LinkedHashSet<>(set));
		}
		if (value instanceof Collection<?> collection) {
			return Collections.unmodifiableList(new ArrayList<>(collection));
		}
		if (value instanceof Map<?, ?> map) {
			return Collections.unmodifiableMap(new LinkedHashMap<>(map));
		}
		if (value != null && value.getClass().isArray()) {
			final int length = Array.getLength(value);
			final Object copy = Array.newInstance(value.getClass().getComponentType(), length);
			System.arraycopy(value, 0, copy, 0, length);
			return copy;
		}
		return value;
	}

	/** Marker for per-call parameter values. */
	record ParameterSupplier(Supplier<?> supplier) {
	}
}
