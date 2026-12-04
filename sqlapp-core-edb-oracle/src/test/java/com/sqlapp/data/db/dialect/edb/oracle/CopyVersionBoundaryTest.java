package com.sqlapp.data.db.dialect.edb.oracle;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresCopyFromBuilder;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresCopyToBuilder;

class CopyVersionBoundaryTest {
	@Test
	void usesPostgresCompatibilityBaseline() {
		var dialect = new EdbOracle17();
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
		assertDoesNotThrow(() -> new PostgresCopyFromBuilder(dialect, "t").onError("ignore").build());
	}

	@Test
	void retainsVersion18FeaturesOnVersion18Baseline() {
		var dialect = new EdbOracle18();
		assertDoesNotThrow(() -> new PostgresCopyToBuilder(dialect, "t").materializedView(true).build());
		assertDoesNotThrow(() -> new PostgresCopyFromBuilder(dialect, "t").onError("ignore").rejectLimit(2).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(dialect, "t").onError("set_null").build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyToBuilder(dialect, "t").format("json").build());
	}
}
