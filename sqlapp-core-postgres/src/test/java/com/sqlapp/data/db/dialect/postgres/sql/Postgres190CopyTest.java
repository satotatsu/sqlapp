package com.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;

class Postgres190CopyTest {
	@Test
	void importsMultipleHeadersAndExplicitNullSubstitution() {
		assertEquals("COPY events FROM STDIN WITH (FORMAT csv, HEADER 3, ON_ERROR set_null, LOG_VERBOSITY verbose)",
				new PostgresCopyFromBuilder(DialectHolder.postgreSQL190, "events").format("csv").header(3)
						.onError("set_null").logVerbosity("verbose").build());
		assertEquals("COPY events FROM STDIN",
				new PostgresCopyFromBuilder(DialectHolder.postgreSQL190, "events").build());
		assertEquals("COPY events FROM STDIN WITH (HEADER true)",
				new PostgresCopyFromBuilder(DialectHolder.postgreSQL180, "events").header(3).header(true).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(DialectHolder.postgreSQL180, "t").header(3).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(DialectHolder.postgreSQL180, "t").onError("set_null").build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(DialectHolder.postgreSQL190, "t").header(-1));
		assertThrows(IllegalArgumentException.class, () -> new PostgresCopyFromBuilder(DialectHolder.postgreSQL190, "t")
				.onError("set_null").rejectLimit(2).build());
		assertThrows(IllegalArgumentException.class, () -> new PostgresCopyFromBuilder(DialectHolder.postgreSQL190, "t")
				.format("binary").onError("set_null").build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyFromBuilder(DialectHolder.postgreSQL190, "t").format("json").build());
	}

	@Test
	void exportsJsonAndPartitionedTablesWithVersionChecks() {
		assertEquals("COPY events TO STDOUT WITH (FORMAT json, FORCE_ARRAY true)",
				new PostgresCopyToBuilder(DialectHolder.postgreSQL190, "events").partitionedTable(true).format("json")
						.forceArray(true).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyToBuilder(DialectHolder.postgreSQL180, "t").format("json").build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyToBuilder(DialectHolder.postgreSQL180, "t").partitionedTable(true).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyToBuilder(DialectHolder.postgreSQL190, "t").forceArray(false).build());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresCopyToBuilder(DialectHolder.postgreSQL190, "t").format("json").header(false).build());
		assertThrows(IllegalArgumentException.class, () -> new PostgresCopyToBuilder(DialectHolder.postgreSQL190, "t")
				.format("json").nullString("").build());
		assertThrows(IllegalArgumentException.class, () -> new PostgresCopyToBuilder(DialectHolder.postgreSQL190, "t")
				.format("json").delimiter(",").build());
		assertThrows(IllegalArgumentException.class, () -> new PostgresCopyToBuilder(DialectHolder.postgreSQL190, "t")
				.format("json").forceQuoteAll(true).build());
	}
}
