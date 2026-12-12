/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.aurora.postgres;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.aurora.postgres.model.AuroraPostgresMigrationModelExecutor;
import com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import com.sqlapp.data.db.dialect.test.postgres.PostgresTransformIntegrationSupport;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

/**
 * Upstream PostgreSQL with explicit test-only JDBC identity; no AWS emulation.
 */
abstract class AuroraPostgresTransformIntegrationSupport extends PostgresTransformIntegrationSupport {
	private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
		try {
			return method.invoke(target, arguments);
		} catch (java.lang.reflect.InvocationTargetException failure) {
			throw failure.getCause();
		}
	}

	@Override
	protected String productName() {
		return "Aurora PostgreSQL";
	}

	@Override
	protected String markerPrefix() {
		return "sqlapp-aurora-postgres-transform:1";
	}

	@Override
	protected Connection adaptConnection(Connection nativeConnection) {
		return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
				(proxy, method, args) -> {
					if (method.getName().equals("getMetaData")) {
						var metadata = nativeConnection.getMetaData();
						return Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { DatabaseMetaData.class }, (p, m, a) -> switch (m.getName()) {
								case "getDatabaseProductName" -> productName();
								case "getConnection" -> proxy;
								default -> invoke(metadata, m, a);
								});
					}
					return invoke(nativeConnection, method, args);
				});
	}

	@Override
	protected javax.sql.DataSource dataSource() throws SQLException {
		var source = super.dataSource();
		return (javax.sql.DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { javax.sql.DataSource.class }, (p, m, a) -> {
					var result = invoke(source, m, a);
					return m.getName().equals("getConnection") ? adaptConnection((Connection) result) : result;
				});
	}

	@Test
	protected void providerAndOwnershipStayDistinctFromOrdinaryPostgres() throws Exception {
		var nativeConnection = connection.unwrap(org.postgresql.jdbc.PgConnection.class);
		assertInstanceOf(AuroraPostgresMigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(connection));
		var postgres = MigrationModelExecutorResolver.resolve(nativeConnection);
		assertInstanceOf(PostgresMigrationModelExecutor.class, postgres);
		assertFalse(postgres instanceof AuroraPostgresMigrationModelExecutor);
		var model = declared();
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'kept'::text AS value");
		assertThrows(IllegalArgumentException.class, () -> postgres.validateModels(nativeConnection, List.of(model)));
		assertEquals("kept", scalar("SELECT value FROM " + relation()));
		sql("DROP TABLE " + relation());
		postgres.beginRun(nativeConnection, List.of(model),
				com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.DEFAULT);
		postgres.materialize(nativeConnection, model, "SELECT 2 AS id, 'native'::text AS value");
		assertThrows(IllegalArgumentException.class, () -> begin(model));
		assertEquals("native", scalar("SELECT value FROM " + relation()));
	}

	@Test
	protected void readOnlyTransactionIsRefusedBeforeLocksOrOutputs() throws Exception {
		connection.rollback();
		sql("SET TRANSACTION READ ONLY");
		var executor = MigrationModelExecutorResolver.resolve(connection);
		assertThrows(IllegalArgumentException.class, () -> executor.beginRun(connection, List.of(declared()),
				com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.DEFAULT));
		assertEquals("on", scalar("SHOW transaction_read_only"));
		assertNull(scalar("SELECT to_regnamespace('" + schema + "')"));
	}

	@Test
	protected void readerRoleChangeAfterBeginRunIsRefusedBeforeStaging() throws Exception {
		var reader = new AtomicBoolean();
		Connection switched = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (p, m, a) -> {
					if (m.getName().equals("createStatement")) {
						var statement = connection.createStatement();
						return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Statement.class },
								(sp, sm, sa) -> {
									if (sm.getName().equals("executeQuery")
											&& sa[0].toString().startsWith("SELECT pg_catalog.pg_is_in_recovery()")
											&& reader.get())
										return statement.executeQuery("SELECT true, 'off'");
									return invoke(statement, sm, sa);
								});
					}
					return invoke(connection, m, a);
				});
		var model = declared();
		var executor = MigrationModelExecutorResolver.resolve(switched);
		executor.beginRun(switched, List.of(model), com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.DEFAULT);
		reader.set(true);
		assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(switched, model, "SELECT 1 AS id, 'x' AS value"));
		assertNull(scalar("SELECT to_regnamespace('" + schema + "')"));
		noStage();
	}
}
