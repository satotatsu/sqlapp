package com.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.*;
import org.testcontainers.oracle.OracleContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/** Validation against an owned disposable local Oracle instance only. */
class OracleExplicitSqlOperationTest {
	private static final OracleContainer DB = new OracleContainer(OracleTestEnvironment.image())
			.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
					.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1521))));

	@BeforeAll
	static void start() {
		DB.start();
	}

	@AfterAll
	static void stop() {
		DB.stop();
	}

	@Test
	void validatesCheckAndRefusesDisabledConstraint() throws Exception {
		try (var connection = DB.createConnection(""); var sql = connection.createStatement()) {
			var dialect = DialectResolver.getInstance().getDialect(connection);
			OracleTestEnvironment.assertExpectedDialect(dialect);
			var registry = dialect.createSqlFactoryRegistry();
			sql.execute("CREATE TABLE \"Check Items\"(id NUMBER)");
			sql.execute("INSERT INTO \"Check Items\" VALUES(-1)");
			sql.execute("ALTER TABLE \"Check Items\" ADD CONSTRAINT \"Positive Amount\" CHECK(id>0) ENABLE NOVALIDATE");
			var table = table(connection, "Check Items");
			var check = new CheckConstraint("Positive Amount", "id>0");
			table.getConstraints().add(check);
			String before = table.asXml();
			String validation = registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst().getSqlText();
			assertState(connection, check.getName(), "ENABLED", "NOT VALIDATED");
			assertThrows(SQLException.class, () -> sql.execute(validation));
			assertState(connection, check.getName(), "ENABLED", "NOT VALIDATED");
			connection.setAutoCommit(false);
			sql.execute("UPDATE \"Check Items\" SET id=1");
			sql.execute(validation);
			assertFalse(connection.getAutoCommit());
			connection.rollback();
			// Oracle validation is DDL: its native implicit commit persists the repair.
			try (var rows = sql.executeQuery("SELECT id FROM \"Check Items\"")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
			}
			assertState(connection, check.getName(), "ENABLED", "VALIDATED");
			assertEquals(before, table.asXml());
			sql.execute("ALTER TABLE \"Check Items\" DISABLE CONSTRAINT \"Positive Amount\"");
			check.setEnable(false);
			assertThrows(IllegalArgumentException.class,
					() -> registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
			assertState(connection, check.getName(), "DISABLED", "NOT VALIDATED");
		}
	}

	@Test
	void validatesForeignKeyOnlyAfterExistingRowsAreRepaired() throws Exception {
		try (var connection = DB.createConnection(""); var sql = connection.createStatement()) {
			var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
			sql.execute("CREATE TABLE \"Parent Items\"(id NUMBER PRIMARY KEY)");
			sql.execute("CREATE TABLE \"Child Items\"(parent_id NUMBER)");
			sql.execute("INSERT INTO \"Child Items\" VALUES(7)");
			sql.execute(
					"ALTER TABLE \"Child Items\" ADD CONSTRAINT \"Parent Link\" FOREIGN KEY(parent_id) REFERENCES \"Parent Items\"(id) ENABLE NOVALIDATE");
			var table = table(connection, "Child Items");
			var foreignKey = new ForeignKeyConstraint();
			foreignKey.setName("Parent Link");
			table.getConstraints().add(foreignKey);
			String validation = registry.createSqlRequired(foreignKey, SqlType.VALIDATE_CONSTRAINT).getFirst()
					.getSqlText();
			assertThrows(SQLException.class, () -> sql.execute(validation));
			assertState(connection, foreignKey.getName(), "ENABLED", "NOT VALIDATED");
			sql.execute("INSERT INTO \"Parent Items\" VALUES(7)");
			sql.execute(validation);
			assertState(connection, foreignKey.getName(), "ENABLED", "VALIDATED");
		}
	}

	@Test
	void validatesPrimaryUniqueAndNamedNotNullConstraints() throws Exception {
		try (var connection = DB.createConnection(""); var sql = connection.createStatement()) {
			var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
			sql.execute(
					"CREATE TABLE \"Key Items\"(id NUMBER, code NUMBER, amount NUMBER CONSTRAINT \"Required Amount\" NOT NULL ENABLE NOVALIDATE)");
			sql.execute("INSERT INTO \"Key Items\" VALUES(1,2,3)");
			sql.execute("ALTER TABLE \"Key Items\" ADD CONSTRAINT \"Primary Key\" PRIMARY KEY(id) ENABLE NOVALIDATE");
			sql.execute("ALTER TABLE \"Key Items\" ADD CONSTRAINT \"Unique Code\" UNIQUE(code) ENABLE NOVALIDATE");
			var table = table(connection, "Key Items");
			table.getConstraints().add(new UniqueConstraint("Primary Key", true));
			table.getConstraints().add(new UniqueConstraint("Unique Code", false));
			table.getConstraints().add(new NotNullConstraint("Required Amount", new Column("amount")));
			for (var constraint : table.getConstraints()) {
				assertState(connection, constraint.getName(), "ENABLED", "NOT VALIDATED");
				sql.execute(
						registry.createSqlRequired(constraint, SqlType.VALIDATE_CONSTRAINT).getFirst().getSqlText());
				assertState(connection, constraint.getName(), "ENABLED", "VALIDATED");
			}
		}
	}

	private static Table table(Connection connection, String name) throws Exception {
		return new Table(name).setSchemaName(connection.getMetaData().getUserName());
	}

	private static void assertState(Connection connection, String name, String status, String validated)
			throws Exception {
		try (var query = connection
				.prepareStatement("SELECT STATUS, VALIDATED FROM USER_CONSTRAINTS WHERE CONSTRAINT_NAME=?")) {
			query.setString(1, name);
			try (var rows = query.executeQuery()) {
				assertTrue(rows.next());
				assertEquals(status, rows.getString(1));
				assertEquals(validated, rows.getString(2));
				assertFalse(rows.next());
			}
		}
	}
}
