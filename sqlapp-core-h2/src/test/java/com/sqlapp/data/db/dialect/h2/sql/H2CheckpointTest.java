package com.sqlapp.data.db.dialect.h2.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.h2.DialectHolder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;

class H2CheckpointTest {
	@Test
	void generatesExplicitConnectedDatabaseCheckpointAcrossVersions() {
		for (var dialect = DialectHolder.defaultDialect; dialect != null; dialect = dialect.getNextVersionDialect()) {
			var registry = dialect.createSqlFactoryRegistry();
			var operations = registry.createSqlRequired(SqlType.CHECKPOINT);
			assertEquals(1, operations.size());
			assertEquals("CHECKPOINT", operations.getFirst().getSqlText());
			assertEquals(SqlType.CHECKPOINT, operations.getFirst().getSqlType());
			assertThrows(UnsupportedOperationException.class,
					() -> registry.createSqlRequired(new Catalog("other"), SqlType.CHECKPOINT));
		}
	}

	@Test
	void executesOnDisposableFileDatabaseAndPreservesCallerRollback(
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		String url = "jdbc:h2:file:" + directory.resolve("checkpoint").toAbsolutePath().toString().replace('\\', '/');
		try (var connection = java.sql.DriverManager.getConnection(url, "SA", "");
				var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE T(ID INT PRIMARY KEY)");
			statement.execute("INSERT INTO T VALUES(1)");
			connection.setAutoCommit(false);
			statement.execute("INSERT INTO T VALUES(2)");
			statement.execute(DialectHolder.defaultDialect.createSqlFactoryRegistry()
					.createSqlRequired(SqlType.CHECKPOINT).getFirst().getSqlText());
			assertFalse(connection.getAutoCommit());
			connection.rollback();
			try (var rows = statement.executeQuery("SELECT COUNT(*) FROM T")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
			}
			connection.rollback();
			statement.execute("SHUTDOWN");
		}
		try (var connection = java.sql.DriverManager.getConnection(url, "SA", "");
				var statement = connection.createStatement()) {
			try (var rows = statement.executeQuery("SELECT ID FROM T")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
				assertFalse(rows.next());
			}
			statement.execute("SHUTDOWN");
		}
	}
}
