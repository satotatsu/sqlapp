package com.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.Table;

/** Explicit operations against owned, disposable local containers only. */
class SqlServerExplicitSqlOperationTest {
	@ParameterizedTest
	@ValueSource(strings = { "2017-latest", "2019-latest", "2022-latest", "2025-latest" })
	void validatesExistingRowsAndCheckpointPreservesCallerRollback(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var connection = db.createConnection(""); var statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE SQLAPP_OPERATIONS");
				statement.execute("USE SQLAPP_OPERATIONS");
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				statement.execute("CREATE SCHEMA [Sales ]] Data]");
				// Embedded closing brackets exercise the SQL Server identifier escaping.
				statement.execute("CREATE TABLE [Sales ]] Data].[Parent Items](id int PRIMARY KEY)");
				statement.execute("CREATE TABLE [Sales ]] Data].[Order Items](id int, parent_id int)");
				statement.execute("INSERT INTO [Sales ]] Data].[Order Items] VALUES(-1, 7)");
				statement.execute(
						"ALTER TABLE [Sales ]] Data].[Order Items] WITH NOCHECK ADD CONSTRAINT [Positive ]] Amount] CHECK(id > 0)");
				statement.execute(
						"ALTER TABLE [Sales ]] Data].[Order Items] WITH NOCHECK ADD CONSTRAINT [Parent Link] FOREIGN KEY(parent_id) REFERENCES [Sales ]] Data].[Parent Items](id)");
				var table = new Table("Order Items").setSchemaName("Sales ] Data");
				var check = new CheckConstraint("Positive ] Amount", "id > 0");
				var foreignKey = new ForeignKeyConstraint();
				foreignKey.setName("Parent Link");
				table.getConstraints().add(check);
				table.getConstraints().add(foreignKey);
				String before = table.asXml();
				String checkSql = registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst()
						.getSqlText();
				String foreignKeySql = registry.createSqlRequired(foreignKey, SqlType.VALIDATE_CONSTRAINT).getFirst()
						.getSqlText();
				assertConstraintState(connection, "sys.check_constraints", check.getName(), false, true);
				assertConstraintState(connection, "sys.foreign_keys", foreignKey.getName(), false, true);
				assertThrows(SQLException.class, () -> statement.execute(checkSql));
				assertThrows(SQLException.class, () -> statement.execute(foreignKeySql));
				assertConstraintState(connection, "sys.check_constraints", check.getName(), false, true);
				assertConstraintState(connection, "sys.foreign_keys", foreignKey.getName(), false, true);
				statement.execute("UPDATE [Sales ]] Data].[Order Items] SET id=1");
				statement.execute("INSERT INTO [Sales ]] Data].[Parent Items] VALUES(7)");
				statement.execute(checkSql);
				statement.execute(foreignKeySql);
				assertConstraintState(connection, "sys.check_constraints", check.getName(), false, false);
				assertConstraintState(connection, "sys.foreign_keys", foreignKey.getName(), false, false);
				assertEquals(before, table.asXml());
				statement.execute("ALTER TABLE [Sales ]] Data].[Order Items] NOCHECK CONSTRAINT [Positive ]] Amount]");
				check.setEnable(false);
				assertThrows(IllegalArgumentException.class,
						() -> registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
				assertConstraintState(connection, "sys.check_constraints", check.getName(), true, true);
				connection.setAutoCommit(false);
				statement.execute("INSERT INTO [Sales ]] Data].[Order Items] VALUES(2,7)");
				statement.execute(registry.createSqlRequired(SqlType.CHECKPOINT).getFirst().getSqlText());
				assertFalse(connection.getAutoCommit());
				connection.rollback();
				try (var rows = statement.executeQuery("SELECT COUNT(*) FROM [Sales ]] Data].[Order Items]")) {
					assertTrue(rows.next());
					assertEquals(1, rows.getInt(1));
				}
				connection.rollback();
			}
		}
	}

	private static void assertConstraintState(Connection connection, String catalog, String name, boolean disabled,
			boolean untrusted) throws Exception {
		try (var query = connection
				.prepareStatement("SELECT is_disabled, is_not_trusted FROM " + catalog + " WHERE name=?")) {
			query.setString(1, name);
			try (var rows = query.executeQuery()) {
				assertTrue(rows.next());
				assertEquals(disabled, rows.getBoolean(1));
				assertEquals(untrusted, rows.getBoolean(2));
				assertFalse(rows.next());
			}
		}
	}
}
