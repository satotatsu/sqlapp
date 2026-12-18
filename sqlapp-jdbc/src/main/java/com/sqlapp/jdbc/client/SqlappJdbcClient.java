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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import javax.sql.DataSource;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.jdbc.sql.SqlParser;
import com.sqlapp.jdbc.sql.SqlRegistry;
import com.sqlapp.jdbc.sql.node.SqlNode;

/**
 * SQL-first JDBC client: ordinary SQL with sqlapp comment templates, typed
 * result mapping, counts and streaming reads.
 *
 * <pre>{@code
 * var jdbc = SqlappJdbcClient.builder(dataSource).build();
 * var query = jdbc.sql("""
 *     SELECT employee_id, employee_name FROM employee
 *     WHERE 1 = 1
 *     /*if departmentId != null*&#47;
 *       AND department_id = /*departmentId*&#47;0
 *     /*end*&#47;
 *     ORDER BY employee_id
 *     """).param("departmentId", departmentId).query(EmployeeSummary.class);
 * List<EmployeeSummary> employees = query.list();
 * long count = query.count();
 * }</pre>
 * <p>
 * The client is immutable and thread-safe after {@link Builder#build()}.
 * Creating it performs no SQL or metadata access; the dialect is resolved from
 * driver metadata on first use unless configured explicitly. Statement
 * builders, open streams and evaluated templates are execution-local.
 * </p>
 */
public final class SqlappJdbcClient {

	/** Default fetch size for {@link SqlQuery#stream()}. */
	public static final int DEFAULT_STREAM_FETCH_SIZE = 500;

	private final ConnectionProvider connectionProvider;
	private final Dialect configuredDialect;
	private volatile Dialect resolvedDialect;
	private final ClassLoader resourceClassLoader;
	private final String resourceRoot;
	private final boolean cacheSqlResources;
	private final SqlRegistry includeRegistry;
	private final Converters converters;
	private final ConcurrentMap<Class<?>, ResultTypeMetadata> typeMetadata = new ConcurrentHashMap<>();
	private final ConcurrentMap<ResourceKey, SqlNode> resourceNodes = new ConcurrentHashMap<>();

	private record ResourceKey(String path, Class<?> dialectClass, Dialect dialect) {
	}

	private SqlappJdbcClient(final Builder builder) {
		this.connectionProvider = builder.connectionProvider;
		this.configuredDialect = builder.dialect;
		this.resourceClassLoader = builder.resourceClassLoader;
		this.resourceRoot = builder.resourceRoot;
		this.cacheSqlResources = builder.cacheSqlResources;
		this.includeRegistry = builder.includeRegistry;
		this.converters = builder.converters;
	}

	/**
	 * A client that acquires a dedicated, owned connection from the data source
	 * for every operation or open stream.
	 */
	public static Builder builder(final DataSource dataSource) {
		return new Builder(ConnectionProvider.of(dataSource));
	}

	/**
	 * A client that borrows the caller's connection and transaction. It never
	 * commits, rolls back, closes or changes settings of the connection.
	 */
	public static Builder builder(final Connection connection) {
		return new Builder(ConnectionProvider.borrowed(connection));
	}

	/**
	 * A client using a custom connection provider, for example a framework
	 * integration.
	 */
	public static Builder builder(final ConnectionProvider connectionProvider) {
		return new Builder(Objects.requireNonNull(connectionProvider, "connectionProvider"));
	}

	/**
	 * Starts a statement from inline SQL text in sqlapp comment-template syntax.
	 */
	public SqlStatement sql(final String sql) {
		return new SqlStatement(this, SqlSource.text(sql));
	}

	/**
	 * Starts a statement from a SQL resource, resolved on the client's class
	 * loader relative to its resource root. The path is used exactly; no
	 * extension or dialect variant is inferred.
	 */
	public SqlStatement sqlResource(final String resourcePath) {
		return new SqlStatement(this, SqlSource.resource(resourcePath));
	}

	/**
	 * Resolves the retrieval profile that {@link SqlQuery#stream()} would select
	 * with the default fetch size. Acquires and releases a connection; executes
	 * no SQL.
	 */
	public StreamingProfile streamingProfile() {
		return withConnection("streamingProfile", lease -> StreamingProfiles.resolve(lease.connection(),
				DEFAULT_STREAM_FETCH_SIZE, StreamingMode.DEFAULT, null));
	}

	/**
	 * The configured dialect, or the dialect resolved from driver metadata. May
	 * acquire a connection on first call.
	 */
	public Dialect dialect() {
		final Dialect dialect = configuredDialect != null ? configuredDialect : resolvedDialect;
		if (dialect != null) {
			return dialect;
		}
		return withConnection("dialect", this::dialect);
	}

	// ---- internal ------------------------------------------------------------

	ConnectionProvider connectionProvider() {
		return connectionProvider;
	}

	Converters converters() {
		return converters;
	}

	Dialect dialect(final ConnectionProvider.ConnectionLease lease) {
		if (configuredDialect != null) {
			return configuredDialect;
		}
		Dialect dialect = resolvedDialect;
		if (dialect == null) {
			dialect = DialectResolver.getInstance().getDialect(lease.connection());
			if (dialect == null) {
				throw new SqlappJdbcException("Cannot resolve a sqlapp dialect for the connection;"
						+ " add the dialect module to the class path or configure Builder.dialect(...)");
			}
			resolvedDialect = dialect;
		}
		return dialect;
	}

	ResultTypeMetadata metadata(final Class<?> type) {
		return typeMetadata.computeIfAbsent(type, ResultTypeMetadata::of);
	}

	SqlNode parse(final String text, final Dialect dialect, final String sourceIdentity) {
		try {
			final SqlNode node = SqlParser.getInstance().parse(dialect, text);
			if (includeRegistry != null) {
				node.setSqlRegistry(includeRegistry);
			}
			return node;
		} catch (final RuntimeException e) {
			throw new SqlTemplateException("Cannot parse the SQL template: " + e.getMessage(), sourceIdentity, e);
		}
	}

	SqlNode resourceNode(final String path, final Dialect dialect) {
		if (!cacheSqlResources) {
			return parse(loadResource(path), dialect, "resource:" + path);
		}
		return resourceNodes.computeIfAbsent(new ResourceKey(path, dialect.getClass(), dialect),
				key -> parse(loadResource(path), dialect, "resource:" + path));
	}

	private String loadResource(final String path) {
		final String fullPath = resourceRoot + (path.startsWith("/") ? path.substring(1) : path);
		try (InputStream input = resourceClassLoader.getResourceAsStream(fullPath)) {
			if (input == null) {
				throw new SqlTemplateException("SQL resource not found on the class path: " + fullPath,
						"resource:" + path, (Throwable) null);
			}
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		} catch (final IOException e) {
			throw new SqlTemplateException("Cannot read SQL resource " + fullPath, "resource:" + path, e);
		}
	}

	@FunctionalInterface
	interface LeaseCallback<R> {
		R apply(ConnectionProvider.ConnectionLease lease) throws SQLException;
	}

	/**
	 * Runs a non-streaming operation on one lease and releases it, preserving
	 * the primary failure.
	 */
	<R> R withConnection(final String sourceIdentity, final LeaseCallback<R> callback) {
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = connectionProvider.acquire();
		} catch (final SQLException e) {
			throw translate("Cannot acquire a connection", e, sourceIdentity);
		}
		Throwable primary = null;
		try {
			return callback.apply(lease);
		} catch (final Throwable e) {
			primary = e;
			throw translate("JDBC operation failed", e, sourceIdentity);
		} finally {
			try {
				lease.release();
			} catch (final SQLException | RuntimeException e) {
				if (primary != null) {
					primary.addSuppressed(e);
				} else {
					throw translate("Cannot release the connection", e, sourceIdentity);
				}
			}
		}
	}

	static RuntimeException translate(final String message, final Throwable failure, final String sourceIdentity) {
		if (failure instanceof SqlappJdbcException) {
			return (SqlappJdbcException) failure;
		}
		if (failure instanceof Error) {
			throw (Error) failure;
		}
		if (failure instanceof SQLException) {
			final SQLException sqlException = (SQLException) failure;
			return new SqlappJdbcException(message + ": " + sqlException.getMessage() + " (SQLState="
					+ sqlException.getSQLState() + ", errorCode=" + sqlException.getErrorCode() + ")", sourceIdentity,
					sqlException);
		}
		if (failure instanceof RuntimeException) {
			return (RuntimeException) failure;
		}
		return new SqlappJdbcException(message + ": " + failure, sourceIdentity, failure);
	}

	/**
	 * Builder of {@link SqlappJdbcClient}.
	 */
	public static final class Builder {
		private final ConnectionProvider connectionProvider;
		private Dialect dialect;
		private ClassLoader resourceClassLoader = defaultClassLoader();
		private String resourceRoot = "";
		private boolean cacheSqlResources = true;
		private SqlRegistry includeRegistry;
		private Converters converters = Converters.getDefault();

		private Builder(final ConnectionProvider connectionProvider) {
			this.connectionProvider = connectionProvider;
		}

		private static ClassLoader defaultClassLoader() {
			final ClassLoader loader = Thread.currentThread().getContextClassLoader();
			return loader != null ? loader : SqlappJdbcClient.class.getClassLoader();
		}

		/**
		 * Uses this dialect instead of resolving it from driver metadata.
		 */
		public Builder dialect(final Dialect dialect) {
			this.dialect = Objects.requireNonNull(dialect, "dialect");
			return this;
		}

		/** Class loader used for {@link SqlappJdbcClient#sqlResource(String)}. */
		public Builder resourceClassLoader(final ClassLoader classLoader) {
			this.resourceClassLoader = Objects.requireNonNull(classLoader, "classLoader");
			return this;
		}

		/**
		 * Class path prefix prepended to resource paths, for example {@code sql/}.
		 */
		public Builder resourceRoot(final String resourceRoot) {
			Objects.requireNonNull(resourceRoot, "resourceRoot");
			String root = resourceRoot.startsWith("/") ? resourceRoot.substring(1) : resourceRoot;
			if (!root.isEmpty() && !root.endsWith("/")) {
				root = root + "/";
			}
			this.resourceRoot = root;
			return this;
		}

		/**
		 * Whether parsed SQL resources are cached per dialect in this client.
		 * Enabled by default; disable during development to pick up edits.
		 */
		public Builder cacheSqlResources(final boolean cacheSqlResources) {
			this.cacheSqlResources = cacheSqlResources;
			return this;
		}

		/** Registry that resolves {@code include} directives in templates. */
		public Builder includeRegistry(final SqlRegistry registry) {
			this.includeRegistry = Objects.requireNonNull(registry, "registry");
			return this;
		}

		/** Value converters used for result mapping. */
		public Builder converters(final Converters converters) {
			this.converters = Objects.requireNonNull(converters, "converters");
			return this;
		}

		public SqlappJdbcClient build() {
			return new SqlappJdbcClient(this);
		}
	}
}
