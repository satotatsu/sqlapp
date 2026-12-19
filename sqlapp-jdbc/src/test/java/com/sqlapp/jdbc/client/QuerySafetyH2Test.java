/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Template loops, supplied resources, bean mapping and failure handling of
 * reads.
 */
class QuerySafetyH2Test {

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE TABLE ITEM (ID INT PRIMARY KEY, NAME VARCHAR(20), BODY CLOB)",
				"INSERT INTO ITEM VALUES (1, 'a', 'x'), (2, 'b', 'y'), (3, 'c', 'z')");
		jdbc = SqlappJdbcClient.builder(database).build();
		database.events.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	// ---- template loops --------------------------------------------------------

	private static final String LOOP = """
			SELECT NAME FROM ITEM WHERE 1 = 0
			/*for(value:values)*/
			OR ID = /*value*/0
			/*end*/
			ORDER BY ID
			""";

	@Test
	void forLoopsBindTheLoopVariable() {
		assertEquals(List.of("a", "c"), jdbc.sql(LOOP).param("values", List.of(1, 3)).query(String.class).list());
	}

	@Test
	void parametersMissingInsideALoopAreReported() {
		final RuntimeException e = assertThrows(RuntimeException.class,
				() -> jdbc.sql(LOOP.replace("/*value*/0", "/*value*/0 AND NAME <> /*absent*/''"))
						.param("values", List.of(1)).query(String.class).list());
		assertTrue(e.getMessage().contains("absent"), e.getMessage());
	}

	// ---- supplied resources ----------------------------------------------------

	private static final class TrackedReader extends StringReader {
		private final AtomicInteger closed;

		TrackedReader(final String text, final AtomicInteger closed) {
			super(text);
			this.closed = closed;
		}

		@Override
		public void close() {
			closed.incrementAndGet();
			super.close();
		}
	}

	@Test
	void suppliedReaderIsBoundAsCharactersAndClosed() {
		final AtomicInteger closed = new AtomicInteger();
		assertEquals("long text", jdbc.sql("SELECT CAST(/*body*/'' AS VARCHAR(20)) FROM ITEM WHERE ID = 1")
				.paramSupplier("body", () -> new TrackedReader("long text", closed)).query(String.class).single());
		assertEquals(1, closed.get());
	}

	@Test
	void unusedSuppliedResourcesAreClosed() {
		final AtomicInteger closed = new AtomicInteger();
		assertEquals(List.of("a"), jdbc.sql("SELECT NAME FROM ITEM WHERE ID = 1")
				.paramSupplier("unused", () -> new TrackedReader("x", closed)).query(String.class).list());
		assertEquals(1, closed.get());
	}

	@Test
	void callerOwnedCloseableParamIsNotClosed() {
		final AtomicInteger closed = new AtomicInteger();
		final java.io.Closeable value = new java.io.Closeable() {
			@Override
			public void close() {
				closed.incrementAndGet();
			}

			@Override
			public String toString() {
				return "a";
			}
		};
		assertEquals(List.of("a"),
				jdbc.sql("SELECT NAME FROM ITEM WHERE ID = 1 /*if tag != null*/ AND NAME = 'a' /*end*/")
						.param("tag", value).query(String.class).list());
		assertEquals(0, closed.get());
	}

	@Test
	void suppliedResourcesAreClosedWhenAnotherSupplierFails() {
		final AtomicInteger closed = new AtomicInteger();
		final IllegalStateException failure = new IllegalStateException("second supplier");
		final RuntimeException e = assertThrows(RuntimeException.class,
				() -> jdbc.sql("SELECT NAME FROM ITEM WHERE BODY = /*a*/'' AND NAME = /*b*/''")
						.paramSupplier("a", () -> new ByteArrayInputStream(new byte[0]) {
							@Override
							public void close() throws IOException {
								closed.incrementAndGet();
							}
						}).paramSupplier("b", () -> {
							throw failure;
						}).query(String.class).list());
		assertTrue(e == failure || e.getCause() == failure, e::toString);
		assertEquals(1, closed.get());
	}

	// ---- sizes and mapping -----------------------------------------------------

	@Test
	void aSecondRowFailsWithoutBeingMapped() {
		final AtomicInteger mapped = new AtomicInteger();
		final RowMapper<Integer> mapper = (resultSet, row) -> {
			mapped.incrementAndGet();
			return resultSet.getInt(1);
		};
		assertThrows(IncorrectResultSizeException.class,
				() -> jdbc.sql("SELECT ID FROM ITEM").query(mapper).optional());
		assertThrows(IncorrectResultSizeException.class, () -> jdbc.sql("SELECT ID FROM ITEM").query(mapper).single());
		assertEquals(2, mapped.get());
		assertEquals(Optional.empty(), jdbc.sql("SELECT ID FROM ITEM WHERE ID = 9").query(mapper).optional());
		assertThrows(IncorrectResultSizeException.class,
				() -> jdbc.sql("SELECT ID FROM ITEM WHERE ID = 9").query(mapper).single());
	}

	public static class Base<T> {
		protected T id;

		public T getId() {
			return id;
		}

		public void setId(final T id) {
			this.id = id;
		}
	}

	/** Overrides the generic setter, so the compiler adds a bridge method. */
	public static class Bridged extends Base<Integer> {
		private String name;

		@Override
		public void setId(final Integer id) {
			this.id = id;
		}

		public void setName(final String name) {
			this.name = name;
		}

		/** Not a setter, so it is no property without a column. */
		public void setup(final String value) {
			throw new AssertionError(value);
		}
	}

	static class Hidden {
		private String name;

		public void setName(final String name) {
			this.name = name;
		}
	}

	public static class Link {
		public static final String URL = "constant";
		private String url;

		public void setURL(final String url) {
			this.url = url;
		}
	}

	@Test
	void genericSettersNonPublicTypesAndAcronymsAreMapped() {
		final Bridged bridged = jdbc.sql("SELECT ID, NAME FROM ITEM WHERE ID = 2").query(Bridged.class).single();
		assertEquals(2, bridged.getId());
		assertEquals("b", bridged.name);
		assertEquals("b", jdbc.sql("SELECT NAME FROM ITEM WHERE ID = 2").query(Hidden.class).single().name);
		assertEquals("b", jdbc.sql("SELECT NAME AS URL FROM ITEM WHERE ID = 2").query(Link.class).single().url);
	}

	@Test
	void columnSettingsOfAScalarResultAreRejected() {
		assertThrows(ResultMappingException.class, () -> jdbc.sql("SELECT NAME FROM ITEM WHERE ID = 1")
				.excludeProperty("name").query(String.class).list());
	}

	// ---- failures --------------------------------------------------------------

	@Test
	void aReleaseFailureAtTheEndOfAStreamIsTranslatedOnce() {
		final AtomicInteger translated = new AtomicInteger();
		final SqlappJdbcClient translating = SqlappJdbcClient.builder(database).exceptionTranslator(e -> {
			translated.incrementAndGet();
			return e;
		}).build();
		database.failing.add("rollback");
		final Stream<Integer> stream = translating.sql("SELECT ID FROM ITEM").query(Integer.class).stream();
		assertThrows(SqlappJdbcException.class, stream::toList);
		assertEquals(1, translated.get());
	}

	@Test
	void aStreamConnectionThatCannotRestoreAutoCommitIsDiscarded() {
		final Stream<Integer> stream = jdbc.sql("SELECT ID FROM ITEM").query(Integer.class).stream();
		assertEquals(1, stream.iterator().next());
		database.failing.add("setAutoCommit");
		assertThrows(SqlappJdbcException.class, stream::close);
		assertTrue(database.events.contains("abort"), database.events::toString);
	}

	@Test
	void anErrorOfAMapperIsNotReplacedByACleanupFailure() {
		final AssertionError error = new AssertionError("mapper");
		final AssertionError thrown = assertThrows(AssertionError.class,
				() -> jdbc.sql("SELECT ID FROM ITEM").query((RowMapper<Integer>) (resultSet, row) -> {
					database.failing.add("close");
					throw error;
				}).list());
		assertSame(error, thrown);
		assertTrue(thrown.getSuppressed().length > 0 && thrown.getSuppressed()[0] instanceof SQLException);
	}
}
