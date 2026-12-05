package com.sqlapp.data.db.dialect.cockroach;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresCopyFromBuilder;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresCopyToBuilder;
import com.sqlapp.data.db.sql.SqlType;

class CopyVersionBoundaryTest {
	@Test
	void usesPostgresCompatibilityBaseline() {
		var dialect = new CockroachDB();
		assertEquals("COPY events FROM STDIN", new PostgresCopyFromBuilder(dialect, "events").build());
		assertEquals("COPY events TO STDOUT", new PostgresCopyToBuilder(dialect, "events").build());
		assertThrows(IllegalArgumentException.class, () -> new PostgresCopyFromBuilder(dialect, "t").header(3).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(dialect, "t").onError("set_null").build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyToBuilder(dialect, "t").format("json").build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyToBuilder(dialect, "t").partitionedTable(true).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyToBuilder(dialect, "t").materializedView(true).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(dialect, "t").onError("ignore").rejectLimit(2).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(dialect, "t").onError("ignore").logVerbosity("silent").build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(dialect, "t").onError("ignore").build());
	}

	@Test
	void rejectsCheckpointBeforeExecution() {
		var registry = new CockroachDB().createSqlFactoryRegistry();
		assertTrue(registry.createSql(SqlType.CHECKPOINT).isEmpty());
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(SqlType.CHECKPOINT));
		var table = new com.sqlapp.data.schemas.Table("events");
		assertFalse(registry.createSqlRequired(table, SqlType.COPY_FROM).isEmpty());
		assertFalse(registry.createSqlRequired(table, SqlType.COPY_TO).isEmpty());
	}
}
