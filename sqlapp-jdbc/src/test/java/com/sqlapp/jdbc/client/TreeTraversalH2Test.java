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

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.jdbc.client.TreeFixture.DetailNote;
import com.sqlapp.jdbc.client.TreeFixture.Invoice;
import com.sqlapp.jdbc.client.TreeFixture.InvoiceLine;
import com.sqlapp.jdbc.client.TreeFixture.Order;
import com.sqlapp.jdbc.client.TreeFixture.OrderDetail;
import com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult;

/** Typed tree traversal with explicit update and delete marks on H2. */
class TreeTraversalH2Test {

	record OrderRow(long orderId, String customer, String status) {
	}

	record DetailRow(long detailId, long orderId, String product, Integer qty) {
	}

	record LineRow(int invoiceNo, int lineNo, String item) {
	}

	static final String READY_ORDERS = "SELECT \"order_id\", \"customer\", \"status\" FROM \"orders\""
			+ " WHERE \"status\" = /*status*/'READY' ORDER BY \"order_id\"";

	TestDatabase database;
	Catalog catalog;
	SqlappJdbcClient jdbc;

	TestDatabase createDatabase() throws Exception {
		return TestDatabase.h2();
	}

	String expectedProfile() {
		return "h2-embedded";
	}

	@BeforeEach
	void setUp() throws Exception {
		database = createDatabase();
		catalog = TreeFixture.catalog();
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
		jdbc = SqlappJdbcClient.builder(database).schema(catalog)
				.register(Order.class, OrderDetail.class, DetailNote.class, Invoice.class, InvoiceLine.class).build();
		// alice READY (pen 2 with a note, ink 1), bob READY (cup 3), carol HOLD (tea
		// 4), dave READY (none)
		final Order alice = order("alice", "READY", new OrderDetail("pen", 2, new DetailNote("fragile")),
				new OrderDetail("ink", 1));
		final Order bob = order("bob", "READY", new OrderDetail("cup", 3));
		final Order carol = order("carol", "HOLD", new OrderDetail("tea", 4));
		final Order dave = order("dave", "READY");
		jdbc.batchInsertTree(List.of(alice, bob, carol, dave));
		jdbc.batchInsertTree(
				List.of(new Invoice(1, "first", List.of(new InvoiceLine(null, 1, "a"), new InvoiceLine(null, 2, "b"))),
						new Invoice(2, "second", List.of(new InvoiceLine(null, 1, "c")))));
		database.events.clear();
	}

	static Order order(final String customer, final String status, final OrderDetail... details) {
		final Order order = new Order(customer, details);
		order.setStatus(status);
		return order;
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	List<OrderRow> orders() {
		return jdbc.sql("SELECT \"order_id\", \"customer\", \"status\" FROM \"orders\" ORDER BY \"order_id\"")
				.query(OrderRow.class).list();
	}

	List<DetailRow> details() {
		return jdbc.sql("SELECT \"detail_id\", \"order_id\", \"product\", \"qty\" FROM \"order_detail\""
				+ " ORDER BY \"detail_id\"").query(DetailRow.class).list();
	}

	List<LineRow> lines() {
		return jdbc.sql("SELECT \"invoice_no\", \"line_no\", \"item\" FROM \"invoice_line\""
				+ " ORDER BY \"invoice_no\", \"line_no\"").query(LineRow.class).list();
	}

	long count(final String table) {
		return jdbc.sql("SELECT COUNT(*) FROM \"" + table + "\"").query(Long.class).single();
	}

	static long executed(final JdbcTreeDataExecutionResult execution, final String table, final SqlType type) {
		return execution.operations().stream().filter(o -> o.table().table().equals(table) && o.operation() == type)
				.mapToLong(o -> o.executed().knownAffectedRows()).sum();
	}

	TreeWriteException failure(final Class<?> rootType, final Consumer<EntitySession> work) {
		return assertThrows(TreeWriteException.class, () -> jdbc.execute(rootType, work));
	}

	@Test
	void traversalAppliesOnlyExplicitMarks() {
		final List<String> visited = new ArrayList<>();
		final TreeWriteResult result = jdbc.execute(Order.class, WriteOptions.defaults().batchSize(2), session -> {
			session.select(Order.class, READY_ORDERS, Map.of("status", "READY"));
			session.select(OrderDetail.class);
			while (session.next(Order.class)) {
				final Order order = session.getEntity(Order.class);
				final boolean cancelled = order.getCustomer().equals("bob");
				while (session.next(OrderDetail.class)) {
					final OrderDetail detail = session.getEntity(OrderDetail.class);
					visited.add(order.getCustomer() + ":" + detail.getProduct());
					assertEquals(order.getOrderId(), detail.getOrderId());
					if (cancelled) {
						session.delete(detail);
					} else if (detail.getProduct().equals("ink")) {
						detail.setQty(10);
						session.update(detail);
					} else {
						detail.setQty(99); // changed, but never marked
					}
				}
				if (cancelled) {
					session.delete(order);
				} else if (order.getCustomer().equals("alice")) {
					order.setStatus("DONE");
					session.update(order);
				}
			}
		});
		assertEquals(List.of("alice:pen", "alice:ink", "bob:cup"), visited);
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals(2, result.getUpdateCount());
		assertEquals(2, result.getDeleteCount());
		assertEquals(0, result.getEntityCount());
		assertEquals(2, result.getExecution().completedRootBatches(), "3 READY roots in batches of 2");
		assertEquals(1, executed(result.getExecution(), "orders", SqlType.UPDATE));
		assertEquals(1, executed(result.getExecution(), "orders", SqlType.DELETE));
		assertEquals(1, executed(result.getExecution(), "order_detail", SqlType.UPDATE));
		assertEquals(1, executed(result.getExecution(), "order_detail", SqlType.DELETE));
		assertTrue(result.getDiagnostics().stream().anyMatch(d -> d.contains(expectedProfile())),
				result.getDiagnostics()::toString);
		final List<OrderRow> orders = orders();
		assertEquals(List.of("alice:DONE", "carol:HOLD", "dave:READY"),
				orders.stream().map(o -> o.customer() + ":" + o.status()).toList());
		assertEquals(List.of("pen:2", "ink:10", "tea:4"),
				details().stream().map(d -> d.product() + ":" + d.qty()).toList());
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void executedRootBatchesAreReleased() {
		final List<Order> extra = new ArrayList<>();
		for (int i = 0; i < 96; i++) {
			extra.add(order("c" + i, "READY", new OrderDetail("p", i)));
		}
		jdbc.batchInsertTree(extra);
		final int[] maxRetained = new int[1];
		final List<Order> visited = new ArrayList<>();
		jdbc.execute(Order.class, WriteOptions.defaults().batchSize(2), session -> {
			session.select(Order.class);
			session.select(OrderDetail.class);
			while (session.next(Order.class)) {
				visited.add(session.getEntity(Order.class));
				while (session.next(OrderDetail.class)) {
					session.getEntity(OrderDetail.class);
				}
				maxRetained[0] = Math.max(maxRetained[0], session.retainedEntityCount());
			}
			assertTrue(assertThrows(RuntimeException.class, () -> session.update(visited.getFirst())).getMessage()
					.contains("sealed and executed in an earlier root batch"));
		});
		assertEquals(100, visited.size());
		assertTrue(maxRetained[0] <= 6, "at most two roots with their children are retained, was " + maxRetained[0]);
	}

	@Test
	void childDeletesRunBeforeParentDeletesWhateverTheMarkingOrder() {
		jdbc.execute(Order.class, session -> {
			session.select(Order.class);
			session.select(OrderDetail.class);
			session.select(DetailNote.class);
			while (session.next(Order.class)) {
				final Order order = session.getEntity(Order.class);
				if (!order.getCustomer().equals("alice")) {
					continue;
				}
				session.delete(order);
				while (session.next(OrderDetail.class)) {
					session.delete(session.getEntity(OrderDetail.class));
					while (session.next(DetailNote.class)) {
						session.delete(session.getEntity(DetailNote.class));
					}
				}
			}
		});
		assertEquals(List.of("bob", "carol", "dave"), orders().stream().map(OrderRow::customer).toList());
		assertEquals(0, count("detail_note"));
		assertEquals(List.of("cup", "tea"), details().stream().map(DetailRow::product).toList());
	}

	@Test
	void deleteSupersedesUpdateAndUpdateAfterDeleteFails() {
		jdbc.execute(Order.class, session -> {
			session.select(Order.class);
			while (session.next(Order.class)) {
				final Order order = session.getEntity(Order.class);
				if (order.getCustomer().equals("dave")) {
					order.setStatus("X");
					session.update(order);
					session.update(order);
					session.delete(order);
				}
			}
		});
		assertEquals(List.of("alice", "bob", "carol"), orders().stream().map(OrderRow::customer).toList());
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.next(Order.class);
			final Order order = session.getEntity(Order.class);
			session.delete(order);
			session.update(order);
		}).getMessage().contains("already marked for delete"));
	}

	@Test
	void entitiesAreStableUntilTheCursorMovesAndSealedAfterwards() {
		final List<Order> seen = new ArrayList<>();
		jdbc.execute(Order.class, session -> {
			session.select(Order.class);
			session.select(OrderDetail.class);
			assertTrue(assertThrows(RuntimeException.class, () -> session.getEntity(Order.class)).getMessage()
					.contains("No current Order"));
			while (session.next(Order.class)) {
				final Order order = session.getEntity(Order.class);
				assertSame(order, session.getEntity(Order.class));
				if (!seen.isEmpty()) {
					final Order previous = seen.getLast();
					previous.setStatus("LATE"); // after sealing: never written
					assertTrue(assertThrows(RuntimeException.class, () -> session.update(previous)).getMessage()
							.contains("sealed"));
				}
				seen.add(order);
				// The previous order's cursor has moved on: no stale child entity is returned.
				assertThrows(RuntimeException.class, () -> session.getEntity(OrderDetail.class));
			}
			assertThrows(RuntimeException.class, () -> session.getEntity(Order.class));
		});
		assertEquals(4, seen.size());
		assertFalse(orders().stream().anyMatch(o -> "LATE".equals(o.status())));
	}

	@Test
	void parentStaysEditableWhileItsChildrenAreTraversed() {
		jdbc.execute(Order.class, session -> {
			session.select(Order.class);
			session.select(OrderDetail.class);
			while (session.next(Order.class)) {
				final Order order = session.getEntity(Order.class);
				int total = 0;
				while (session.next(OrderDetail.class)) {
					total += session.getEntity(OrderDetail.class).getQty();
				}
				session.update(order);
				order.setStatus("Q" + total); // captured at sealing, after marking
			}
		});
		assertEquals(List.of("Q3", "Q3", "Q4", "Q0"), orders().stream().map(OrderRow::status).toList());
	}

	@Test
	void newChildrenCanBeAddedBelowSelectedRows() {
		final List<OrderDetail> added = new ArrayList<>();
		final TreeWriteResult result = jdbc.execute(Order.class, session -> {
			session.select(Order.class);
			session.select(OrderDetail.class);
			while (session.next(Order.class)) {
				final Order order = session.getEntity(Order.class);
				final OrderDetail detail = session.newEntity(order, OrderDetail::new);
				detail.setProduct("gift");
				detail.setQty(1);
				added.add(detail);
				int visited = 0;
				while (session.next(OrderDetail.class)) {
					assertTrue(!"gift".equals(session.getEntity(OrderDetail.class).getProduct()),
							"new rows are not traversed as selected rows");
					visited++;
				}
				assertTrue(visited <= 2);
			}
		});
		assertEquals(4, result.getEntityCount());
		assertEquals(4, details().stream().filter(d -> d.product().equals("gift")).count());
		for (final OrderDetail detail : added) {
			assertTrue(detail.getDetailId() != null && detail.getOrderId() != null, "keys are written back");
		}
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.newEntity(Order::new);
		}).getMessage().contains("cannot be created while its cursor is open"));
	}

	@Test
	void recordsUseReplacementsAndKeepTheirOriginalKeys() {
		final TreeWriteResult result = jdbc.execute(Invoice.class, session -> {
			session.select(Invoice.class);
			session.select(InvoiceLine.class);
			while (session.next(Invoice.class)) {
				final Invoice invoice = session.getEntity(Invoice.class);
				session.update(invoice, new Invoice(invoice.invoiceNo(), invoice.title() + "!", null));
				session.update(invoice, new Invoice(invoice.invoiceNo(), invoice.title() + "?", null));
				while (session.next(InvoiceLine.class)) {
					final InvoiceLine line = session.getEntity(InvoiceLine.class);
					if (line.lineNo() == 2) {
						session.delete(line);
					} else {
						session.update(line,
								new InvoiceLine(line.invoiceNo(), line.lineNo(), line.item().toUpperCase()));
					}
				}
			}
		});
		assertEquals(4, result.getUpdateCount(), "two invoices and two lines");
		assertEquals(1, result.getDeleteCount());
		assertEquals(List.of("first?", "second?"),
				jdbc.sql("SELECT \"title\" FROM \"invoice\" ORDER BY \"invoice_no\"").query(String.class).list());
		assertEquals(List.of(new LineRow(1, 1, "A"), new LineRow(2, 1, "C")), lines());
		assertTrue(failure(Invoice.class, session -> {
			session.select(Invoice.class);
			session.next(Invoice.class);
			final Invoice invoice = session.getEntity(Invoice.class);
			session.update(invoice, new Invoice(invoice.invoiceNo() + 10, "x", null));
		}).getMessage().contains("primary-key columns cannot be updated"));
		assertTrue(failure(Invoice.class, session -> {
			session.select(Invoice.class);
			session.next(Invoice.class);
			session.update(session.getEntity(Invoice.class));
		}).getMessage().contains("update(original, replacement)"));
	}

	@Test
	void keyAndRelationshipChangesAreRejected() {
		final List<DetailRow> before = details();
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.select(OrderDetail.class);
			session.next(Order.class);
			session.next(OrderDetail.class);
			final OrderDetail detail = session.getEntity(OrderDetail.class);
			detail.setOrderId(detail.getOrderId() + 100);
			session.update(detail);
		}).getMessage().contains("parent relationship columns cannot be updated"));
		assertEquals(before, details(), "nothing was written");
	}

	@Test
	void foreignKeyFailureOfAnUnmarkedChildIsPreservedAndRolledBack() {
		final TreeWriteException failure = failure(Order.class, session -> {
			session.select(Order.class);
			session.next(Order.class);
			session.delete(session.getEntity(Order.class)); // alice still has details
		});
		assertEquals(WriteException.Reason.EXECUTION_FAILED, failure.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, failure.getResult().getTransactionOutcome());
		assertEquals(4, count("orders"));
		assertTrue(database.events.contains("rollback"));
	}

	@Test
	void deletingAParentOfAnUpdatedChildIsRejected() {
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.select(OrderDetail.class);
			session.next(Order.class);
			final Order order = session.getEntity(Order.class);
			session.next(OrderDetail.class);
			session.update(session.getEntity(OrderDetail.class));
			session.delete(order);
		}).getMessage().contains("marked for update below"));
		assertEquals(4, count("orders"));
	}

	@Test
	void readOnlyProjectionsCanBeTraversedButNotUpdated() {
		final List<String> customers = new ArrayList<>();
		jdbc.execute(Order.class, session -> {
			session.select(Order.class, "SELECT \"order_id\", \"customer\" FROM \"orders\" ORDER BY \"order_id\"");
			while (session.next(Order.class)) {
				customers.add(session.getEntity(Order.class).getCustomer());
			}
		});
		assertEquals(List.of("alice", "bob", "carol", "dave"), customers);
		final TreeWriteException failure = failure(Order.class, session -> {
			session.select(Order.class, "SELECT \"order_id\", \"customer\" FROM \"orders\" ORDER BY \"order_id\"");
			session.next(Order.class);
			session.update(session.getEntity(Order.class));
		});
		assertEquals(WriteException.Reason.UNSUPPORTED, failure.getReason());
		assertTrue(failure.getMessage().contains("lacks the columns [status]"), failure::getMessage);
	}

	@Test
	void invalidTraversalIsRejected() {
		assertTrue(failure(Order.class, session -> session.next(Order.class)).getMessage()
				.contains("has not been selected"));
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.select(OrderDetail.class);
			session.next(OrderDetail.class);
		}).getMessage().contains("needs a current Order"));
		assertTrue(failure(Order.class, session -> {
			session.select(OrderDetail.class);
			session.next(OrderDetail.class);
		}).getMessage().contains("select every ancestor"));
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.next(Order.class);
			session.select(OrderDetail.class);
		}).getMessage().contains("before the first next"));
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.select(Order.class);
		}).getMessage().contains("already selected"));
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.select(OrderDetail.class, "SELECT * FROM \"order_detail\"", Map.of());
		}).getMessage().contains("Only the root query takes parameters"));
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.next(Order.class);
			session.delete(new Order("detached"));
		}).getMessage().contains("only active entities of this session"));
		assertTrue(failure(Order.class, session -> {
			session.select(Order.class);
			session.next(Order.class);
			session.delete(session.newEntity(session.getEntity(Order.class), OrderDetail::new));
		}).getMessage().contains("omit its creation"));
		assertEquals(4, count("orders"));
	}

	@Test
	void profilesDescribeKnownAndGenericDrivers() throws Exception {
		assertEquals("postgresql",
				TreeTraversalProfiles.resolve(connection("PostgreSQL JDBC Driver", "jdbc:postgresql://db/x")).mode());
		assertEquals("mysql", TreeTraversalProfiles
				.resolve(connection("MySQL Connector/J", "jdbc:mysql://db/x?useCursorFetch=true")).mode());
		assertEquals("mariadb",
				TreeTraversalProfiles.resolve(connection("MariaDB Connector/J", "jdbc:mariadb://db/x")).mode());
		assertEquals("oracle",
				TreeTraversalProfiles.resolve(connection("Oracle JDBC driver", "jdbc:oracle:thin:@db:1521/x")).mode());
		assertEquals("sqlserver", TreeTraversalProfiles
				.resolve(connection("Microsoft JDBC Driver for SQL Server", "jdbc:sqlserver://db")).mode());
		assertEquals("db2", TreeTraversalProfiles
				.resolve(connection("IBM Data Server Driver for JDBC and SQLJ", "jdbc:db2://db:50000/test")).mode());
		assertEquals("h2-server",
				TreeTraversalProfiles.resolve(connection("H2 JDBC Driver", "jdbc:h2:tcp://localhost/x")).mode());
		assertEquals("hsqldb-server", TreeTraversalProfiles
				.resolve(connection("HSQL Database Engine Driver", "jdbc:hsqldb:hsql://localhost/x")).mode());
		assertEquals("hsqldb-in-process",
				TreeTraversalProfiles.resolve(connection("HSQL Database Engine Driver", "jdbc:hsqldb:mem:x")).mode());
		assertEquals("jdbc-default",
				TreeTraversalProfiles.resolve(connection("Custom JDBC Driver", "jdbc:custom://db/x")).mode());
	}

	@Test
	void mysqlConnectorWithoutCursorFetchIsRejectedBeforeAnyQuery() throws Exception {
		try (Connection raw = database.getConnection()) {
			raw.setAutoCommit(false);
			// Any query would fail with the injected error instead.
			final SqlappJdbcClient mysql = SqlappJdbcClient
					.builder(FaultInjection.wrap(raw, "MySQL Connector/J", "jdbc:mysql://db/app",
							Set.of("Connection.prepareStatement")))
					.dialect(jdbc.dialect()).schema(catalog).register(Order.class, OrderDetail.class, DetailNote.class)
					.build();
			final TreeWriteException failure = assertThrows(TreeWriteException.class,
					() -> mysql.execute(Order.class, session -> {
						session.select(Order.class);
						session.next(Order.class);
					}));
			assertEquals(WriteException.Reason.UNSUPPORTED, failure.getReason());
			assertTrue(failure.getMessage().contains("useCursorFetch=true"), failure.getMessage());

			final SqlappJdbcClient cursor = SqlappJdbcClient
					.builder(FaultInjection.wrap(raw, "MySQL Connector/J", "jdbc:mysql://db/app?useCursorFetch=true",
							Set.of()))
					.dialect(jdbc.dialect()).schema(catalog).register(Order.class, OrderDetail.class, DetailNote.class)
					.build();
			final List<String> customers = new ArrayList<>();
			cursor.execute(Order.class, session -> {
				session.select(Order.class);
				while (session.next(Order.class)) {
					customers.add(session.getEntity(Order.class).getCustomer());
				}
			});
			assertEquals(List.of("alice", "bob", "carol", "dave"), customers);
			raw.rollback();
		}
	}

	@Test
	void duplicateColumnNamesInRootOrChildSelectAreRejected() {
		final TreeWriteException rootFailure = assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Order.class, session -> {
					session.select(Order.class, "SELECT o.*, o.\"order_id\" FROM \"orders\" o ORDER BY o.\"order_id\"",
							Map.of());
					session.next(Order.class);
				}));
		assertTrue(rootFailure.getMessage().contains("Duplicate column"), rootFailure.getMessage());

		final TreeWriteException childFailure = assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Order.class, session -> {
					session.select(Order.class);
					session.select(OrderDetail.class,
							"SELECT d.*, o.\"order_id\" FROM \"order_detail\" d JOIN \"orders\" o ON d.\"order_id\" = o.\"order_id\"");
					while (session.next(Order.class)) {
						session.next(OrderDetail.class);
					}
				}));
		assertTrue(childFailure.getMessage().contains("Duplicate column"), childFailure.getMessage());
	}

	static Connection connection(final String driverName, final String url) {
		final DatabaseMetaData metaData = (DatabaseMetaData) Proxy.newProxyInstance(
				TreeTraversalH2Test.class.getClassLoader(), new Class<?>[] { DatabaseMetaData.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getDriverName" -> driverName;
				case "getDriverVersion" -> "1";
				case "getURL" -> url;
				default -> throw new UnsupportedOperationException(method.getName());
				});
		return (Connection) Proxy.newProxyInstance(TreeTraversalH2Test.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("getMetaData")) {
						return metaData;
					}
					throw new UnsupportedOperationException(method.getName());
				});
	}
}
