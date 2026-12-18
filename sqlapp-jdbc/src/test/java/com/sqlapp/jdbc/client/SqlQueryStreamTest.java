/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SqlQueryStreamTest {

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE TABLE item (id INT PRIMARY KEY, name VARCHAR(20))",
				"INSERT INTO item SELECT X, 'n' || X FROM SYSTEM_RANGE(1, 2000)");
		jdbc = SqlappJdbcClient.builder(database).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private SqlQuery<Integer> ids(final AtomicInteger mapped) {
		return jdbc.sql("SELECT id FROM item ORDER BY id").query((rs, row) -> {
			mapped.incrementAndGet();
			return rs.getInt(1);
		});
	}

	@Test
	void advancesLazilyAndReleasesOnClose() {
		final AtomicInteger mapped = new AtomicInteger();
		try (Stream<Integer> rows = ids(mapped).stream()) {
			final Iterator<Integer> iterator = rows.iterator();
			assertEquals(0, mapped.get(), "opening the stream maps no rows");
			assertEquals(1, iterator.next());
			assertEquals(2, iterator.next());
			assertEquals(2, mapped.get(), "rows are mapped on demand");
			assertEquals(1, database.opened.get() - database.closed.get(), "the stream holds one connection");
		}
		assertEquals(database.opened.get(), database.closed.get());
		assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)", "close"), database.events,
				"owned read scope disables auto-commit, ends with rollback and restores the setting");
	}

	@Test
	void shortCircuitDoesNotExhaustAndCloseIsIdempotent() {
		final AtomicInteger mapped = new AtomicInteger();
		final Stream<Integer> rows = ids(mapped).stream();
		assertEquals(List.of(1, 2, 3), rows.limit(3).toList());
		assertTrue(mapped.get() < 2000);
		assertEquals(1, database.opened.get() - database.closed.get(), "terminal operations do not close");
		rows.close();
		rows.close();
		assertEquals(database.opened.get(), database.closed.get());
		assertEquals(1, database.events.stream().filter("close"::equals).count());
	}

	@Test
	void eofReleasesAutomatically() {
		final Stream<Integer> rows = ids(new AtomicInteger()).stream();
		assertEquals(2000, rows.mapToInt(Integer::intValue).count());
		assertEquals(database.opened.get(), database.closed.get(), "EOF releases before close");
		rows.close();
	}

	@Test
	void emptyResult() {
		try (Stream<String> rows = jdbc.sql("SELECT name FROM item WHERE id < 0").query(String.class).stream()) {
			assertEquals(0, rows.count());
		}
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void consumerAndMappingFailuresRelease() {
		try (Stream<Integer> rows = ids(new AtomicInteger()).stream()) {
			assertThrows(IllegalStateException.class, () -> rows.forEach(id -> {
				if (id == 5) {
					throw new IllegalStateException("consumer");
				}
			}));
		}
		assertEquals(database.opened.get(), database.closed.get());

		final Stream<Integer> failing = jdbc.sql("SELECT id FROM item ORDER BY id").query((rs, row) -> {
			if (row == 3) {
				throw new IllegalArgumentException("mapping");
			}
			return rs.getInt(1);
		}).stream();
		assertThrows(IllegalArgumentException.class, failing::toList);
		assertEquals(database.opened.get(), database.closed.get(), "mapping failure releases without close");
		failing.close();
	}

	@Test
	void openFailureReleasesPartiallyAcquiredResources() {
		assertThrows(SqlappJdbcException.class,
				() -> jdbc.sql("SELECT no_such_column FROM item").query(Integer.class).stream());
		assertEquals(database.opened.get(), database.closed.get());
		assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)", "close"), database.events);
		assertThrows(SqlTemplateException.class, () -> jdbc.sql("SELECT /*missing*/1").query(Integer.class).stream());
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void borrowedConnectionIsNeverChanged() throws Exception {
		try (Connection connection = database.rawConnection()) {
			connection.setAutoCommit(false);
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).build();
			try (Stream<String> rows = borrowed.sql("SELECT name FROM item WHERE id <= 2 ORDER BY id")
					.query(String.class).stream()) {
				assertEquals(List.of("n1", "n2"), rows.toList());
			}
			assertFalse(connection.isClosed());
			assertFalse(connection.getAutoCommit());
			assertEquals(2, borrowed.sql("SELECT name FROM item WHERE id <= 2").query(String.class).list().size());
			assertFalse(connection.isClosed());
		}
	}

	@Test
	void cleanupFailuresAreSuppressedOrSurfaced() throws Exception {
		try (Connection raw = database.rawConnection()) {
			final Connection connection = FaultInjection.wrap(raw, null, null, Set.of("ResultSet.close"));
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).build();
			final Stream<Integer> rows = borrowed.sql("SELECT id FROM item").query(Integer.class).stream();
			rows.findFirst();
			final SqlappJdbcException failure = assertThrows(SqlappJdbcException.class, rows::close);
			assertTrue(failure.getCause().getMessage().contains("ResultSet.close"));
			rows.close(); // idempotent after a failed close

			final Stream<Integer> failing = borrowed.sql("SELECT id FROM item").<Integer>query((rs, row) -> {
				throw new IllegalArgumentException("primary");
			}).stream();
			final IllegalArgumentException primary = assertThrows(IllegalArgumentException.class, failing::toList);
			assertEquals(1, primary.getSuppressed().length, "cleanup failure is attached to the primary failure");
		}
	}

	@Test
	void executeFailureReleasesStatement() throws Exception {
		try (Connection raw = database.rawConnection()) {
			final Connection connection = FaultInjection.wrap(raw, null, null,
					Set.of("PreparedStatement.executeQuery"));
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).build();
			assertThrows(SqlappJdbcException.class,
					() -> borrowed.sql("SELECT id FROM item").query(Integer.class).stream());
			assertThrows(SqlappJdbcException.class,
					() -> borrowed.sql("SELECT id FROM item").query(Integer.class).list());
			assertFalse(raw.isClosed());
		}
	}

	@Test
	void parallelAndCrossThreadUseIsRejected() throws Exception {
		try (Stream<Integer> rows = ids(new AtomicInteger()).stream()) {
			final Iterator<Integer> iterator = rows.iterator();
			final Throwable[] failure = new Throwable[1];
			final Thread thread = new Thread(() -> {
				try {
					iterator.next();
				} catch (final Throwable e) {
					failure[0] = e;
				}
			});
			thread.start();
			thread.join();
			assertTrue(failure[0] instanceof IllegalStateException);
		}
		try (Stream<Integer> rows = ids(new AtomicInteger()).stream().parallel()) {
			assertEquals(2000, rows.count(), "a parallel request degrades to sequential traversal");
		}
	}

	@Test
	void driverPrerequisites() throws Exception {
		try (Connection raw = database.rawConnection()) {
			final SqlappJdbcClient postgres = SqlappJdbcClient
					.builder(FaultInjection.wrap(raw, "PostgreSQL JDBC Driver", null, Set.of())).build();
			raw.setAutoCommit(true);
			final StreamingConfigurationException autoCommit = assertThrows(StreamingConfigurationException.class,
					() -> postgres.sql("SELECT id FROM item").query(Integer.class).stream());
			assertTrue(autoCommit.getMessage().contains("auto-commit"));
			raw.setAutoCommit(false);
			try (Stream<Integer> rows = postgres.sql("SELECT id FROM item").query(Integer.class).stream()) {
				assertEquals(2000, rows.count());
			}
			assertEquals("postgresql-cursor-fetch", postgres.streamingProfile().mode());

			final SqlappJdbcClient mysql = SqlappJdbcClient
					.builder(FaultInjection.wrap(raw, "MySQL Connector/J", "jdbc:mysql://db/app", Set.of())).build();
			final StreamingConfigurationException cursor = assertThrows(StreamingConfigurationException.class,
					() -> mysql.sql("SELECT id FROM item").query(Integer.class).stream());
			assertTrue(cursor.getMessage().contains("useCursorFetch=true"));
			final SqlappJdbcClient mysqlCursor = SqlappJdbcClient.builder(
					FaultInjection.wrap(raw, "MySQL Connector/J", "jdbc:mysql://db/app?useCursorFetch=true", Set.of()))
					.build();
			assertEquals("mysql-cursor-fetch", mysqlCursor.streamingProfile().mode());
			assertThrows(StreamingConfigurationException.class, () -> jdbc.sql("SELECT id FROM item")
					.streamingMode(StreamingMode.MYSQL_ROW_BY_ROW).query(Integer.class).stream());

			final SqlappJdbcClient sqlServer = SqlappJdbcClient
					.builder(FaultInjection.wrap(raw, "Microsoft JDBC Driver 12.8 for SQL Server",
							"jdbc:sqlserver://db;responseBuffering=full", Set.of()))
					.build();
			assertThrows(StreamingConfigurationException.class,
					() -> sqlServer.sql("SELECT id FROM item").query(Integer.class).stream());

			final StreamingProfile embedded = jdbc.streamingProfile();
			assertEquals("embedded-forward-only", embedded.mode());
			assertEquals(SqlappJdbcClient.DEFAULT_STREAM_FETCH_SIZE, embedded.fetchSize());
			assertFalse(embedded.boundedBufferingVerified());
		}
	}

	@Test
	void fetchSizeMustBePositive() {
		assertThrows(IllegalArgumentException.class, () -> jdbc.sql("SELECT 1").fetchSize(0));
		assertThrows(IllegalArgumentException.class, () -> jdbc.sql("SELECT 1").fetchSize(Integer.MIN_VALUE));
	}
}
