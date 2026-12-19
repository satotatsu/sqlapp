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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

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

class TreeInsertH2Test {

	record DetailRow(long detailId, long orderId, String product, Integer qty) {
	}

	record NoteRow(long noteId, long detailId, String text) {
	}

	record LineRow(int invoiceNo, int lineNo, String item) {
	}

	TestDatabase database;
	Catalog catalog;
	SqlappJdbcClient jdbc;

	TestDatabase createDatabase() throws Exception {
		return TestDatabase.h2();
	}

	@BeforeEach
	void setUp() throws Exception {
		database = createDatabase();
		catalog = TreeFixture.catalog();
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
		jdbc = client(SqlappJdbcClient.builder(database));
	}

	SqlappJdbcClient client(final SqlappJdbcClient.Builder builder) {
		return builder.schema(catalog)
				.register(Order.class, OrderDetail.class, DetailNote.class, Invoice.class, InvoiceLine.class).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	long count(final String table) {
		return jdbc.sql("SELECT COUNT(*) FROM \"" + table + "\"").query(Long.class).single();
	}

	List<DetailRow> details() {
		return jdbc.sql("SELECT \"detail_id\", \"order_id\", \"product\", \"qty\" FROM \"order_detail\""
				+ " ORDER BY \"detail_id\"").query(DetailRow.class).list();
	}

	List<NoteRow> notes() {
		return jdbc.sql("SELECT \"note_id\", \"detail_id\", \"text\" FROM \"detail_note\" ORDER BY \"note_id\"")
				.query(NoteRow.class).list();
	}

	static long executed(final JdbcTreeDataExecutionResult execution, final String table) {
		return execution.operations().stream()
				.filter(o -> o.table().table().equals(table) && o.operation() == SqlType.INSERT)
				.mapToLong(o -> o.executed().knownAffectedRows()).sum();
	}

	@Test
	void insertTreePropagatesGeneratedKeysThroughThreeLevels() {
		final DetailNote note = new DetailNote("fragile");
		final OrderDetail pen = new OrderDetail("pen", 2, note);
		final OrderDetail ink = new OrderDetail("ink", 1);
		final Order order = new Order("alice", pen, ink);
		final TreeWriteResult result = jdbc.insertTree(order);
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals(4, result.getEntityCount());
		assertEquals(1, result.getRootCount());
		assertNotNull(order.getOrderId());
		assertEquals(order.getOrderId(), pen.getOrderId());
		assertEquals(order.getOrderId(), ink.getOrderId());
		assertEquals(pen.getDetailId(), note.detailId);
		assertNotNull(note.noteId);
		assertEquals(List.of(new DetailRow(pen.getDetailId(), order.getOrderId(), "pen", 2),
				new DetailRow(ink.getDetailId(), order.getOrderId(), "ink", 1)), details());
		assertEquals(List.of(new NoteRow(note.noteId, pen.getDetailId(), "fragile")), notes());
		assertEquals(Map.of("order_id", order.getOrderId()), result.generatedValuesOf(order));
		assertEquals(1, executed(result.getExecution(), "orders"));
		assertEquals(2, executed(result.getExecution(), "order_detail"));
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void batchInsertTreeRunsRootBatches() {
		final List<Order> orders = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			orders.add(new Order("c" + i, new OrderDetail("p" + i, i), new OrderDetail("q" + i, i)));
		}
		final TreeWriteResult result = jdbc.batchInsertTree(orders, WriteOptions.defaults().batchSize(2));
		assertEquals(3, result.getExecution().completedRootBatches());
		assertEquals(1, result.getExecution().commits());
		assertEquals(15, result.getEntityCount());
		for (final Order order : orders) {
			for (final OrderDetail detail : order.getDetails()) {
				assertEquals(order.getOrderId(), detail.getOrderId());
			}
		}
		assertEquals(10, details().size());
		for (final DetailRow row : details()) {
			final Order owner = orders.stream().filter(o -> o.getOrderId() == row.orderId()).findFirst().orElseThrow();
			assertTrue(owner.getDetails().stream().anyMatch(d -> d.getProduct().equals(row.product())));
		}
	}

	@Test
	void recordsStayUnchangedAndReportPropagatedKeys() {
		final InvoiceLine first = new InvoiceLine(null, 1, "a");
		final InvoiceLine second = new InvoiceLine(7, 2, "b");
		final Invoice invoice = new Invoice(7, "seven", List.of(first, second));
		final TreeWriteResult result = jdbc.insertTree(invoice);
		assertNull(first.invoiceNo());
		assertEquals(7, result.generatedValuesOf(first).get("invoice_no"));
		assertEquals(List.of(new LineRow(7, 1, "a"), new LineRow(7, 2, "b")),
				jdbc.sql("SELECT \"invoice_no\", \"line_no\", \"item\" FROM \"invoice_line\" ORDER BY \"line_no\"")
						.query(LineRow.class).list());
	}

	@Test
	void mismatchedChildForeignKeyFailsAndRollsBack() {
		final Invoice invoice = new Invoice(8, "eight", List.of(new InvoiceLine(9, 1, "x")));
		final TreeWriteException e = assertThrows(TreeWriteException.class, () -> jdbc.insertTree(invoice));
		assertEquals(WriteException.Reason.INVALID_INPUT, e.getReason());
		assertTrue(e.getMessage().contains("does not match its parent key"), e.getMessage());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertEquals(0, count("invoice"));

		final OrderDetail detail = new OrderDetail("pen", 1);
		detail.setOrderId(5L);
		final TreeWriteException generated = assertThrows(TreeWriteException.class,
				() -> jdbc.insertTree(new Order("bob", detail)));
		assertTrue(generated.getMessage().contains("leave the foreign key null"), generated.getMessage());
	}

	@Test
	void nullChildCollectionInsertsNoChildren() {
		final Order order = new Order("carol");
		order.setDetails(null);
		jdbc.insertTree(order);
		assertEquals(1, count("orders"));
		assertEquals(0, count("order_detail"));
	}

	@Test
	void sharedInstancesAndSuppliedGeneratedKeysAreRejected() {
		final OrderDetail shared = new OrderDetail("pen", 1);
		final TreeWriteException e = assertThrows(TreeWriteException.class,
				() -> jdbc.batchInsertTree(List.of(new Order("a", shared), new Order("b", shared))));
		assertTrue(e.getMessage().contains("already registered"), e.getMessage());
		final Order withId = new Order("c");
		withId.setOrderId(99L);
		assertThrows(TreeWriteException.class, () -> jdbc.insertTree(withId));
		assertEquals(0, count("orders"));
	}

	@Test
	void sessionCreatesRootsAndChildrenProcedurally() {
		final List<Order> created = new ArrayList<>();
		final TreeWriteResult result = jdbc.execute(Order.class, WriteOptions.defaults().batchSize(2), session -> {
			for (int i = 0; i < 3; i++) {
				final Order order = session.newEntity(Order::new);
				order.setCustomer("c" + i);
				for (int j = 0; j < 2; j++) {
					final OrderDetail detail = session.newEntity(order, OrderDetail::new);
					detail.setProduct("p" + i + j);
					detail.setQty(j);
				}
				order.setStatus("NEW");
				created.add(order);
			}
		});
		assertEquals(9, result.getEntityCount());
		assertEquals(2, result.getExecution().completedRootBatches());
		assertEquals(6, details().size());
		assertEquals(3,
				jdbc.sql("SELECT COUNT(*) FROM \"orders\" WHERE \"status\" = 'NEW'").query(Long.class).single());
		created.forEach(o -> assertNotNull(o.getOrderId()));
	}

	@Test
	void sealedRootsIgnoreLaterChangesAndRejectChildren() {
		final AtomicReference<Order> first = new AtomicReference<>();
		final TreeWriteException e = assertThrows(TreeWriteException.class, () -> jdbc.execute(Order.class, session -> {
			first.set(session.newEntity(Order::new));
			first.get().setCustomer("before");
			session.newEntity(Order::new).setCustomer("second");
			session.newEntity(first.get(), OrderDetail::new);
		}));
		assertTrue(e.getMessage().contains("sealed root"), e.getMessage());
		assertEquals(0, count("orders"));

		jdbc.execute(Order.class, session -> {
			final Order order = session.newEntity(Order::new);
			order.setCustomer("before");
			session.newEntity(Order::new).setCustomer("second");
			order.setCustomer("after sealing");
		});
		assertEquals(List.of("before", "second"),
				jdbc.sql("SELECT \"customer\" FROM \"orders\" ORDER BY \"order_id\"").query(String.class).list());
	}

	@Test
	void sessionRejectsInvalidRegistrations() {
		final Order outsider = new Order("x");
		assertTrue(assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Order.class, session -> session.newEntity(outsider, OrderDetail::new))).getMessage()
				.contains("not created"));
		assertTrue(assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Order.class, session -> session.newEntity(() -> null))).getMessage()
				.contains("returned null"));
		assertTrue(assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Order.class, session -> session.newEntity(OrderDetail::new))).getMessage()
				.contains("not the root"));
		assertTrue(assertThrows(TreeWriteException.class, () -> jdbc.execute(Order.class, session -> {
			final Order order = session.newEntity(Order::new);
			session.newEntity(order, DetailNote::new);
		})).getMessage().contains("not a declared child"));
		final AtomicReference<EntitySession> escaped = new AtomicReference<>();
		jdbc.execute(Order.class, escaped::set);
		assertThrows(IllegalStateException.class, () -> escaped.get().newEntity(Order::new));
		assertEquals(0, count("orders"));
	}

	@Test
	void callbackFailurePropagatesAndRollsBack() {
		final IllegalStateException failure = new IllegalStateException("business rule");
		final RuntimeException thrown = assertThrows(RuntimeException.class,
				() -> jdbc.execute(Order.class, WriteOptions.defaults().batchSize(1), session -> {
					session.newEntity(Order::new).setCustomer("a");
					session.newEntity(Order::new).setCustomer("b");
					session.newEntity(Order::new).setCustomer("c");
					throw failure;
				}));
		assertSame(failure, thrown);
		assertEquals(0, count("orders"), "earlier executed batches are rolled back");
		assertTrue(database.events.contains("rollback"));
	}

	@Test
	void borrowedConnectionStaysPending() throws Exception {
		try (Connection connection = database.rawConnection()) {
			final SqlappJdbcClient borrowed = client(SqlappJdbcClient.builder(connection));
			assertEquals(WriteException.Reason.TRANSACTION_REQUIRED,
					assertThrows(TreeWriteException.class, () -> borrowed.insertTree(new Order("a"))).getReason());
			connection.setAutoCommit(false);
			final TreeWriteResult result = borrowed.insertTree(new Order("a", new OrderDetail("p", 1)));
			assertEquals(TransactionOutcome.PENDING, result.getTransactionOutcome());
			assertEquals(1L, borrowed.sql("SELECT COUNT(*) FROM \"orders\"").query(Long.class).single(),
					"the caller's transaction sees the uncommitted rows");
			connection.rollback();
		}
		assertEquals(0, count("orders"), "the caller decides the outcome");
	}

	public static class Orphan {
		public Long id;
	}

	@DbTable("orders")
	public static class OrderWithUnregisteredChild {
		public Long orderId;
		public String customer;
		public String status;
		@DbChildren
		public List<Orphan> children;
	}

	@DbTable("order_detail")
	public static class PartialDetail {
		public Long detailId;
		public Long orderId;
		public String product;
	}

	@DbTable("orders")
	public static class OrderWithPartialDetails {
		public Long orderId;
		public String customer;
		public String status;
		@DbChildren
		public List<PartialDetail> details;
	}

	@Test
	void treeMappingErrors() {
		assertTrue(
				assertThrows(MappingException.class,
						() -> SqlappJdbcClient.builder(database).schema(catalog)
								.register(OrderWithUnregisteredChild.class).build())
						.getMessage().contains("not registered"));
		final SqlappJdbcClient partial = SqlappJdbcClient.builder(database).schema(catalog)
				.register(OrderWithPartialDetails.class, PartialDetail.class).build();
		assertTrue(assertThrows(MappingException.class, () -> partial.insertTree(new OrderWithPartialDetails()))
				.getMessage().contains("does not map [qty]"));
		assertTrue(
				assertThrows(MappingException.class, () -> SqlappJdbcClient.builder(database).schema(catalog)
						.register(EntityMapping.of(Invoice.class).child(Order.class))
						.register(EntityMapping.of(Order.class).exclude("details")).register(InvoiceLine.class).build())
						.getMessage().contains("exactly one foreign key"),
				"relationships are resolved when the client is built");
	}

	@DbTable("seq_order")
	public static class SeqOrder {
		@DbId
		public Long id;
		public String customer;
		@DbChildren
		public List<SeqOrderLine> lines = new ArrayList<>();

		public SeqOrder() {
		}

		SeqOrder(final String customer, final SeqOrderLine... lines) {
			this.customer = customer;
			this.lines.addAll(List.of(lines));
		}
	}

	@DbTable("seq_order_line")
	public static class SeqOrderLine {
		@DbId
		public Long id;
		public Long orderId;
		public String product;

		public SeqOrderLine() {
		}

		SeqOrderLine(final String product) {
			this.product = product;
		}
	}

	@Test
	void sequenceBackedTreeInsertsPropagateKeys() throws Exception {
		database.execute("CREATE SEQUENCE \"seq_order_seq\" START WITH 10 INCREMENT BY 1",
				"CREATE SEQUENCE \"seq_line_seq\" START WITH 100 INCREMENT BY 1",
				"CREATE TABLE \"seq_order\" (\"id\" BIGINT PRIMARY KEY, \"customer\" VARCHAR(50) NOT NULL)",
				"CREATE TABLE \"seq_order_line\" (\"id\" BIGINT PRIMARY KEY, \"order_id\" BIGINT NOT NULL,"
						+ " \"product\" VARCHAR(50) NOT NULL,"
						+ " CONSTRAINT \"fk_seq_order_line\" FOREIGN KEY (\"order_id\") REFERENCES \"seq_order\" (\"id\"))");
		final com.sqlapp.data.schemas.Schema schema = new com.sqlapp.data.schemas.Schema();
		schema.getSequences().add(new com.sqlapp.data.schemas.Sequence("seq_order_seq"));
		schema.getSequences().add(new com.sqlapp.data.schemas.Sequence("seq_line_seq"));
		final com.sqlapp.data.schemas.Table parent = new com.sqlapp.data.schemas.Table("seq_order");
		parent.getColumns()
				.add(new com.sqlapp.data.schemas.Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT)
						.setNotNull(true).setSequenceName("seq_order_seq"));
		parent.getColumns().add(new com.sqlapp.data.schemas.Column("customer")
				.setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR).setLength(50).setNotNull(true));
		parent.setPrimaryKey("pk_seq_order", parent.getColumns().get("id"));
		final com.sqlapp.data.schemas.Table child = new com.sqlapp.data.schemas.Table("seq_order_line");
		child.getColumns()
				.add(new com.sqlapp.data.schemas.Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT)
						.setNotNull(true).setSequenceName("seq_line_seq"));
		child.getColumns().add(new com.sqlapp.data.schemas.Column("order_id")
				.setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT).setNotNull(true));
		child.getColumns().add(new com.sqlapp.data.schemas.Column("product")
				.setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR).setLength(50).setNotNull(true));
		child.setPrimaryKey("pk_seq_order_line", child.getColumns().get("id"));
		child.getConstraints().addForeignKeyConstraint("fk_seq_order_line", child.getColumns().get("order_id"),
				parent.getColumns().get("id"));
		schema.getTables().add(parent);
		schema.getTables().add(child);
		final SqlappJdbcClient seqClient = SqlappJdbcClient.builder(database).schema(schema)
				.register(SeqOrder.class, SeqOrderLine.class).build();

		final SeqOrder order = new SeqOrder("alice", new SeqOrderLine("pen"), new SeqOrderLine("ink"));
		final TreeWriteResult result = seqClient.insertTree(order);
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals(10L, order.id);
		assertEquals(List.of(100L, 101L), order.lines.stream().map(l -> l.id).toList());
		assertEquals(List.of(10L, 10L), order.lines.stream().map(l -> l.orderId).toList());
	}
}
