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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.TreeFixture.DetailNote;
import com.sqlapp.jdbc.client.TreeFixture.Order;
import com.sqlapp.jdbc.client.TreeFixture.OrderDetail;
import com.sqlapp.jdbc.client.WriteEntities.Employee;

/**
 * Connection cleanup of owned connections on H2: a connection whose
 * transaction end is unconfirmed is aborted instead of having auto-commit
 * restored, and cleanup failures after a completed write are reported.
 */
class LeaseCleanupH2Test {

	TestDatabase database;
	SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		final Catalog catalog = WriteFixture.catalog();
		final Schema schema = catalog.getSchemas().get(0);
		for (final Schema treeSchema : TreeFixture.catalog().getSchemas()) {
			for (final Table table : treeSchema.getTables().toArray(new Table[0])) {
				schema.getTables().add(table);
			}
		}
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
		jdbc = SqlappJdbcClient.builder(database).schema(catalog)
				.register(Employee.class, Order.class, OrderDetail.class, DetailNote.class).build();
		database.events.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	long count(final String table) {
		return jdbc.sql("SELECT COUNT(*) FROM \"" + table + "\"").query(Long.class).single();
	}

	@Test
	void failedRollbackOfAWriteDiscardsTheConnectionInsteadOfCommitting() {
		database.failing.add("rollback");
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.batchInsert(List.of(new Employee(null, "R1", "a", null, null),
						new Employee(null, "R1", "duplicate", null, null))));
		assertEquals(TransactionOutcome.UNKNOWN, e.getResult().getTransactionOutcome());
		assertTrue(database.events.contains("abort"), database.events::toString);
		assertFalse(database.events.contains("setAutoCommit(true)"), database.events::toString);
		database.failing.clear();
		assertEquals(0, count("employee"), "the first row must not be committed by restoring auto-commit");
	}

	@Test
	void failedRollbackOfATreeExecutionDiscardsTheConnection() {
		database.failing.add("rollback");
		final IllegalStateException failure = new IllegalStateException("business rule");
		final RuntimeException thrown = assertThrows(RuntimeException.class,
				() -> jdbc.execute(Order.class, WriteOptions.defaults().batchSize(1), session -> {
					session.newEntity(() -> new Order("a"));
					session.newEntity(() -> new Order("b"));
					throw failure;
				}));
		assertSame(failure, thrown);
		assertTrue(database.events.contains("abort"), database.events::toString);
		assertFalse(database.events.contains("setAutoCommit(true)"), database.events::toString);
		database.failing.clear();
		assertEquals(0, count("orders"), "the executed root batch must not be committed");
	}

	@Test
	void failedRollbackAfterACallbackTreeWriteExceptionDiscardsTheConnection() {
		database.failing.add("rollback");
		final TreeWriteException failure = new TreeWriteException("thrown by the callback",
				WriteException.Reason.INVALID_INPUT, null, null);
		final TreeWriteException thrown = assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Order.class, WriteOptions.defaults().batchSize(1), session -> {
					session.newEntity(() -> new Order("a"));
					session.newEntity(() -> new Order("b"));
					throw failure;
				}));
		assertSame(failure, thrown);
		assertTrue(database.events.contains("abort"), database.events::toString);
		assertFalse(database.events.contains("setAutoCommit(true)"), database.events::toString);
		database.failing.clear();
		assertEquals(0, count("orders"), "the executed root batch must not be committed");
	}

	@Test
	void failedRollbackOfAStreamReadScopeDiscardsTheConnection() {
		final Stream<Long> stream = jdbc.sql("SELECT COUNT(*) FROM \"employee\"").query(Long.class).stream();
		assertEquals(List.of(0L), stream.limit(1).toList());
		database.failing.add("rollback");
		assertThrows(SqlappJdbcException.class, stream::close);
		assertTrue(database.events.contains("abort"), database.events::toString);
		assertFalse(database.events.contains("setAutoCommit(true)"), database.events::toString);
	}

	@Test
	void releaseFailureAfterACommittedWriteIsReportedWithTheCommittedResult() {
		database.failing.add("close");
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.insert(new Employee(null, "C1", "a", null, null)));
		assertEquals(WriteException.Reason.CLEANUP_FAILED, e.getReason());
		assertEquals(TransactionOutcome.COMMITTED, e.getResult().getTransactionOutcome());
		assertEquals(1, e.getResult().getEntries().size());
		database.failing.clear();
		assertEquals(1, count("employee"));
	}

	@Test
	void releaseFailureAfterACommittedTreeWriteIsReportedWithTheCommittedResult() {
		database.failing.add("close");
		final TreeWriteException e = assertThrows(TreeWriteException.class,
				() -> jdbc.insertTree(new Order("a", new OrderDetail("pen", 1))));
		assertEquals(WriteException.Reason.CLEANUP_FAILED, e.getReason());
		assertEquals(TransactionOutcome.COMMITTED, e.getResult().getTransactionOutcome());
		assertEquals(2, e.getResult().getEntityCount());
		database.failing.clear();
		assertEquals(1, count("orders"));
	}
}
