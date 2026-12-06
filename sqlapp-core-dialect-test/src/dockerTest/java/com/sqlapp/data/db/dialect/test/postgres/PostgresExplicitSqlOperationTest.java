package com.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresCopyFromBuilder;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Owned containers only; verifies counts, warnings, failure propagation and
 * caller-owned rollback.
 */
class PostgresExplicitSqlOperationTest {
	@ParameterizedTest
	@ValueSource(strings = { "postgres:18.4", "postgres:19.0" })
	void executesCheckpointValidationAndStreamCopy(String image) throws Exception {
		try (var db = new PostgreSQLContainer(image).withDatabaseName("operations").withUsername("sqlapp_test")
				.withPassword(UUID.randomUUID().toString()).withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))))) {
			db.start();
			try (var connection = db.createConnection(""); var statement = connection.createStatement()) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				statement.execute(registry.createSqlRequired(SqlType.CHECKPOINT).getFirst().getSqlText());
				statement.execute("CREATE SCHEMA \"Transfer Data\"");
				statement.execute(
						"CREATE TABLE \"Transfer Data\".events(id integer, computed integer GENERATED ALWAYS AS (id+1) STORED)");
				var table = new Table("events").setSchemaName("Transfer Data");
				table.getColumns().add(new Column("id"));
				table.getColumns().add(new Column("computed").setFormula("id + 1"));
				var executor = dialect.getCopyExecutor();
				connection.setAutoCommit(false);
				var input = new StringReader("1\n2\n") {
					@Override
					public void close() {
						fail("COPY must not close the caller's Reader");
					}
				};
				var imported = executor.copyFrom(connection, table, input);
				assertEquals(2, imported.rowCount());
				assertTrue(imported.warnings().isEmpty());
				assertFalse(connection.getAutoCommit());
				var output = new StringWriter() {
					@Override
					public void close() {
						fail("COPY must not close the caller's Writer");
					}
				};
				assertEquals(2, executor.copyTo(connection, table, output).rowCount());
				assertEquals("1\n2\n", output.toString());
				connection.rollback();
				try (var rows = statement.executeQuery("SELECT count(*) FROM \"Transfer Data\".events")) {
					assertTrue(rows.next());
					assertEquals(0, rows.getInt(1));
				}
				String permissive = new PostgresCopyFromBuilder(dialect, "Transfer Data", "events").column("id")
						.onError("ignore").build();
				var ignored = executor.copyFrom(connection, new SqlOperation(permissive, SqlType.COPY_FROM),
						new StringReader("bad\n3\n"));
				assertEquals(1, ignored.rowCount());
				assertFalse(ignored.warnings().isEmpty());
				assertNotNull(connection.getWarnings());
				assertTrue(executor.copyFrom(connection, table, new StringReader("4\n")).warnings().isEmpty());
				connection.rollback();
				assertThrows(SQLException.class, () -> executor.copyFrom(connection, table, new StringReader("bad\n")));
				assertFalse(connection.getAutoCommit());
				connection.rollback();
				Reader failedInput = new Reader() {
					@Override
					public int read(char[] text, int offset, int length) throws IOException {
						throw new IOException("input failed");
					}

					@Override
					public void close() {
						fail("COPY must not close a failed Reader");
					}
				};
				assertThrows(IOException.class, () -> executor.copyFrom(connection, table, failedInput));
				connection.rollback();
				statement.execute("INSERT INTO \"Transfer Data\".events(id) VALUES (-1)");
				statement.execute(
						"ALTER TABLE \"Transfer Data\".events ADD CONSTRAINT positive CHECK (id > 0) NOT VALID");
				connection.commit();
				var check = new CheckConstraint("positive", "id > 0");
				table.getConstraints().add(check);
				String validate = registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst()
						.getSqlText();
				assertThrows(SQLException.class, () -> statement.execute(validate));
				connection.rollback();
				statement.execute("DELETE FROM \"Transfer Data\".events WHERE id < 0");
				statement.execute(validate);
				try (var rows = statement
						.executeQuery("SELECT convalidated FROM pg_constraint WHERE conname='positive'")) {
					assertTrue(rows.next());
					assertTrue(rows.getBoolean(1));
				}
				connection.rollback();
				assertFalse(connection.isClosed());
			}
		}
	}
}
