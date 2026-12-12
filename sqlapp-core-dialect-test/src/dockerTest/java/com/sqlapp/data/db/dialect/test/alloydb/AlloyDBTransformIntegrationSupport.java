/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.alloydb;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.alloydb.model.AlloyDBMigrationModelExecutor;
import com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import com.sqlapp.data.db.dialect.test.postgres.PostgresTransformIntegrationSupport;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

/**
 * Official Omni engines with real automatic identification; no product-name
 * wrapper.
 */
abstract class AlloyDBTransformIntegrationSupport extends PostgresTransformIntegrationSupport {
	@Override
	protected String productName() {
		return "AlloyDB";
	}

	@Override
	protected String markerPrefix() {
		return "sqlapp-alloydb-transform:1";
	}

	@Override
	protected PostgreSQLContainer newContainer() {
		return new PostgreSQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("postgres"))
				.withSharedMemorySize(256L * 1024 * 1024).withStartupTimeout(Duration.ofMinutes(3));
	}

	private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (java.lang.reflect.InvocationTargetException failure) {
			throw failure.getCause();
		}
	}

	@Test
	protected void identifiesRealOmniAndDoesNotChangeColumnarConfiguration() throws Exception {
		assertEquals("AlloyDB", DialectResolver.getInstance().getDialect(connection).getProductName());
		assertInstanceOf(AlloyDBMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(connection));
		Object setting = scalar("SELECT current_setting('google_columnar_engine.enabled')");
		var model = declared();
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'kept'::text AS value");
		assertEquals(setting, scalar("SELECT current_setting('google_columnar_engine.enabled')"));
		assertEquals("AlloyDB", begin(model).transactionEvidence(connection).product());
	}

	@Test
	protected void ownershipCannotCrossPostgresAuroraAndAlloyDBProviders() throws Exception {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		var postgres = new PostgresMigrationModelExecutor(
				DialectResolver.getInstance().getDialect("PostgreSQL", major, 0, null));
		var aurora = MigrationModelExecutorResolver
				.resolve(DialectResolver.getInstance().getDialect("aurora-postgresql", major, 0, null));
		var model = declared();
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'omni'::text AS value");
		assertThrows(IllegalArgumentException.class, () -> postgres.validateModels(connection, List.of(model)));
		assertThrows(IllegalArgumentException.class, () -> aurora.validateModels(connection, List.of(model)));
		assertEquals("omni", scalar("SELECT value FROM " + relation()));
		for (var foreign : List.of(postgres, aurora)) {
			sql("DROP TABLE " + relation());
			foreign.beginRun(connection, List.of(model), MigrationModelExecutionSettings.DEFAULT);
			foreign.materialize(connection, model, "SELECT 2 AS id, 'foreign'::text AS value");
			assertThrows(IllegalArgumentException.class, () -> begin(model));
			assertEquals("foreign", scalar("SELECT value FROM " + relation()));
		}
	}

	@Test
	protected void rejectsReadOnlyTransactionsBeforeLocksAndOutputCreation() throws Exception {
		connection.rollback();
		sql("SET TRANSACTION READ ONLY");
		var executor = MigrationModelExecutorResolver.resolve(connection);
		assertThrows(IllegalArgumentException.class,
				() -> executor.beginRun(connection, List.of(declared()), MigrationModelExecutionSettings.DEFAULT));
		assertEquals("on", scalar("SHOW transaction_read_only"));
		assertNull(scalar("SELECT to_regnamespace('" + schema + "')"));
	}

	@Test
	protected void rechecksReaderStatusAfterBeginRunWithoutCreatingStages() throws Exception {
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
		executor.beginRun(switched, List.of(model), MigrationModelExecutionSettings.DEFAULT);
		reader.set(true);
		assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(switched, model, "SELECT 1 AS id, 'x' AS value"));
		assertNull(scalar("SELECT to_regnamespace('" + schema + "')"));
		noStage();
	}
}
