/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.aurora.mysql;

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
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.aurora.mysql.model.AuroraMySqlMigrationModelExecutor;
import com.sqlapp.data.db.dialect.mysql.model.MySqlMigrationModelExecutor;
import com.sqlapp.data.db.dialect.test.mysql.MySqlTransformIntegrationSupport;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

/**
 * Upstream compatibility only: JDBC identity is overridden; this is not AWS
 * Aurora.
 */
abstract class AuroraMySqlTransformIntegrationSupport extends MySqlTransformIntegrationSupport {
	private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
		try {
			return method.invoke(target, arguments);
		} catch (java.lang.reflect.InvocationTargetException failure) {
			throw failure.getCause();
		}
	}

	@Override
	protected Connection adaptConnection(Connection nativeConnection) {
		return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
				(proxy, method, args) -> {
					if (method.getName().equals("getMetaData")) {
						var metadata = nativeConnection.getMetaData();
						return Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { DatabaseMetaData.class }, (p, m, a) -> switch (m.getName()) {
								case "getDatabaseProductName" -> "Aurora MySQL";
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
	void ordinaryMySqlStillResolvesItsOwnProviderAndAuroraIsExplicitlySelected() throws Exception {
		try (var connection = connection()) {
			var nativeConnection = connection.unwrap(com.mysql.cj.jdbc.JdbcConnection.class);
			assertEquals("MySQL", DialectResolver.getInstance().getDialect(nativeConnection).getProductName());
			assertInstanceOf(MySqlMigrationModelExecutor.class,
					MigrationModelExecutorResolver.resolve(nativeConnection));
			assertInstanceOf(AuroraMySqlMigrationModelExecutor.class,
					MigrationModelExecutorResolver.resolve(connection));
		}
	}

	@Test
	void ownershipCannotBeAdoptedAcrossAuroraAndMySqlProviders() throws Exception {
		try (var connection = connection()) {
			var nativeConnection = connection.unwrap(com.mysql.cj.jdbc.JdbcConnection.class);
			var mysql = MigrationModelExecutorResolver.resolve(nativeConnection);
			var view = new MigrationModel("mysql_owned_view", "SELECT 1 AS id", Materialization.VIEW);
			mysql.materialize(nativeConnection, view, view.sql());
			var aurora = MigrationModelExecutorResolver.resolve(connection);
			assertThrows(IllegalArgumentException.class, () -> aurora.validateModels(connection, List.of(view)));
			var table = model("aurora_owned_table", Materialization.TABLE);
			aurora.materialize(connection, table, table.sql());
			assertThrows(IllegalArgumentException.class, () -> mysql.validateModels(nativeConnection, List.of(table)));
			assertEquals(1, integer(connection, "SELECT id FROM aurora_owned_table"));
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(
							"SELECT TABLE_COMMENT FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='aurora_owned_table'")) {
				assertTrue(rows.next());
				assertTrue(rows.getString(1).startsWith("sqlapp-aurora-mysql-table:1:"));
			}
		}
	}

	@Test
	void rejectsReaderRoleChangesEvenAfterPreflightWithoutCreatingOutputs() throws Exception {
		for (boolean jdbcFlag : List.of(false, true))
			try (var connection = connection()) {
				var reader = new AtomicBoolean();
				Connection switched = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
						new Class<?>[] { Connection.class }, (p, m, a) -> {
							if (m.getName().equals("isReadOnly") && jdbcFlag)
								return reader.get();
							if (m.getName().equals("createStatement") && !jdbcFlag) {
								var statement = connection.createStatement();
								return Proxy.newProxyInstance(getClass().getClassLoader(),
										new Class<?>[] { Statement.class }, (s, sm, sa) -> {
											if (sm.getName().equals("executeQuery")
													&& "SELECT @@global.innodb_read_only".equals(sa[0]) && reader.get())
												return statement.executeQuery("SELECT 1");
											return invoke(statement, sm, sa);
										});
							}
							return invoke(connection, m, a);
						});
				var executor = MigrationModelExecutorResolver.resolve(switched);
				var model = model("reader_output_" + jdbcFlag, Materialization.TABLE);
				executor.validateModels(switched, List.of(model));
				reader.set(true);
				assertThrows(IllegalArgumentException.class, () -> executor.materialize(switched, model, model.sql()));
				assertTrue(connection.getAutoCommit());
				assertEquals(0, integer(connection,
						"SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='"
								+ model.name() + "'"));
			}
	}
}
