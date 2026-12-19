/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.TreeFixture.DetailNote;
import com.sqlapp.jdbc.client.TreeFixture.Order;
import com.sqlapp.jdbc.client.TreeFixture.OrderDetail;
import com.sqlapp.jdbc.client.WriteEntities.Employee;

/** Reported outcomes, connection state and session checks of object writes. */
class WriteSafetyH2Test {

	public static class Region {
		public Integer regionNo;
		@DbChildren
		public List<Area> areas = new java.util.ArrayList<>();
	}

	public static class Area {
		public Integer regionNo;
		public Integer areaNo;
		@DbChildren
		public List<Spot> spots = new java.util.ArrayList<>();
	}

	public static class Spot {
		public Integer regionNo;
		public Integer areaNo;
		public Integer spotNo;
	}

	private static Table keyed(final String name, final String... keys) {
		final Table table = new Table(name);
		for (final String key : keys) {
			table.getColumns().add(new Column(key).setDataType(DataType.INT).setNotNull(true));
		}
		table.setPrimaryKey("pk_" + name, table.getColumns().toArray(new Column[0]));
		return table;
	}

	private static Column[] columns(final Table table, final String... names) {
		return List.of(names).stream().map(table.getColumns()::get).toArray(Column[]::new);
	}

	/** region, area and spot share the leading columns of their primary keys. */
	private static void addIdentifyingTree(final Schema schema) {
		final Table region = keyed("region", "region_no");
		final Table area = keyed("area", "region_no", "area_no");
		final Table spot = keyed("spot", "region_no", "area_no", "spot_no");
		schema.getTables().add(region);
		schema.getTables().add(area);
		schema.getTables().add(spot);
		area.getConstraints().addForeignKeyConstraint("fk_area_region", columns(area, "region_no"),
				columns(region, "region_no"));
		spot.getConstraints().addForeignKeyConstraint("fk_spot_area", columns(spot, "region_no", "area_no"),
				columns(area, "region_no", "area_no"));
	}

	private TestDatabase database;
	private Catalog catalog;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		catalog = WriteFixture.catalog();
		final Schema schema = catalog.getSchemas().get(0);
		for (final Schema treeSchema : TreeFixture.catalog().getSchemas()) {
			for (final Table table : treeSchema.getTables().toArray(new Table[0])) {
				schema.getTables().add(table);
			}
		}
		addIdentifyingTree(schema);
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
		jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class, Order.class,
				OrderDetail.class, DetailNote.class, Region.class, Area.class, Spot.class).build();
		database.events.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	private long count(final String table) {
		return jdbc.sql("SELECT COUNT(*) FROM \"" + table + "\"").query(Long.class).single();
	}

	private static Employee employee(final String code) {
		return new Employee(null, code, "n", null, null);
	}

	// ---- outcomes --------------------------------------------------------------

	@Test
	void aBorrowedConnectionWithAutoCommitHasNoPendingTransaction() throws Exception {
		try (Connection connection = database.getConnection()) {
			final WriteException e = assertThrows(WriteException.class, () -> SqlappJdbcClient.builder(connection)
					.schema(catalog).register(Employee.class).build().insert(employee("B1")));
			assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason());
			assertEquals(TransactionOutcome.NOT_REQUIRED, e.getResult().getTransactionOutcome());
			assertFalse(e.getMessage().contains("roll back"), e.getMessage());
		}
	}

	@Test
	void aConnectionThatCannotRestoreAutoCommitIsDiscarded() {
		final SqlappJdbcClient failing = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class)
				.exceptionTranslator(e -> e).build();
		final TreeWriteException e = assertThrows(TreeWriteException.class, () -> {
			failing.execute(Employee.class, session -> {
				// Only the restoration at the end fails.
				database.failing.add("setAutoCommit");
				session.newEntity(() -> employee("A1"));
			});
		});
		assertEquals(WriteException.Reason.CLEANUP_FAILED, e.getReason());
		assertTrue(database.events.contains("abort"), database.events::toString);
		database.failing.clear();
		assertEquals(1, count("employee"));
	}

	@Test
	void aFailedCommitOfATreeIsReportedAsACommitFailure() {
		database.failing.add("commit");
		final TreeWriteException e = assertThrows(TreeWriteException.class, () -> jdbc.insertTree(new Order("a")));
		assertEquals(WriteException.Reason.COMMIT_FAILED, e.getReason());
		assertEquals(TransactionOutcome.UNKNOWN, e.getResult().getTransactionOutcome());
		assertTrue(database.events.contains("abort"), database.events::toString);
	}

	@Test
	void theCleanupFailureSurvivesAnExceptionTranslator() {
		final SqlappJdbcClient translating = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class)
				.exceptionTranslator(e -> new IllegalArgumentException("translated", e)).build();
		translating.insert(employee("D1"));
		database.failing.add("close");
		final IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> translating.insert(employee("D1")));
		assertTrue(e.getCause().getSuppressed().length > 0, "the close failure must be attached");
	}

	@Test
	void anErrorInATreeCallbackRollsBackAndPropagates() {
		final AssertionError error = new AssertionError("callback");
		assertSame(error, assertThrows(AssertionError.class,
				() -> jdbc.execute(Order.class, WriteOptions.defaults().batchSize(1), session -> {
					session.newEntity(() -> new Order("a"));
					session.newEntity(() -> new Order("b"));
					throw error;
				})));
		assertTrue(database.events.contains("rollback"), database.events::toString);
		assertEquals(0, count("orders"));
	}

	// ---- inputs ----------------------------------------------------------------

	@DbTable("order_line")
	public static class Misplaced extends Employee {
		public Integer orderId;
		public Integer lineNo;
	}

	@Test
	void duplicateMatchKeysAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> WriteOptions.defaults().matchKey("code", "code"));
	}

	@Test
	void aDatabaseDefaultOfAGeneratedKeyStillReturnsTheKey() {
		final Employee employee = employee("G1");
		jdbc.insert(employee, WriteOptions.defaults().useDatabaseDefault("id"));
		assertNotNull(employee.getId());
	}

	public static class WithTransientDuplicate extends Employee {
		@DbTransient
		public String name;
	}

	@Test
	void aTransientFieldMayRepeatAnInheritedName() {
		assertEquals(1, EntityBinding.candidates(WithTransientDuplicate.class).stream()
				.filter(candidate -> candidate.name().equals("name")).count());
	}

	// ---- sessions --------------------------------------------------------------

	@Test
	void anInstanceOfAnExecutedRootBatchCannotBeRegisteredAgain() {
		final OrderDetail shared = new OrderDetail("pen", 1);
		final TreeWriteException e = assertThrows(TreeWriteException.class,
				() -> jdbc.batchInsertTree(List.of(new Order("a", shared), new Order("b"), new Order("c", shared)),
						WriteOptions.defaults().batchSize(1)));
		assertEquals(WriteException.Reason.INVALID_INPUT, e.getReason());
		assertEquals(0, count("orders"));
	}

	@Test
	void keysMayBeRepeatedInEachLevelOfAnIdentifyingTree() {
		final Region region = region(7, 7, 7);
		jdbc.insertTree(region);
		assertEquals(1, count("spot"));
		final TreeWriteException e = assertThrows(TreeWriteException.class, () -> jdbc.insertTree(region(8, null, 9)));
		assertEquals(WriteException.Reason.INVALID_INPUT, e.getReason());
		assertEquals(1, count("spot"));
	}

	private static Region region(final Integer regionNo, final Integer ofArea, final Integer ofSpot) {
		final Region region = new Region();
		region.regionNo = regionNo;
		final Area area = new Area();
		area.regionNo = ofArea;
		area.areaNo = 1;
		final Spot spot = new Spot();
		spot.regionNo = ofSpot;
		spot.areaNo = 1;
		spot.spotNo = 1;
		region.areas.add(area);
		area.spots.add(spot);
		return region;
	}

	@Test
	void descendantsOfADeletedAncestorCannotBeUpdatedOrAdded() {
		jdbc.insertTree(new Order("a", new OrderDetail("pen", 1, new DetailNote("note"))));
		final TreeWriteException added = assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Order.class, session -> {
					session.select(Order.class);
					session.select(OrderDetail.class);
					session.next(Order.class);
					final Order order = session.getEntity(Order.class);
					session.next(OrderDetail.class);
					final OrderDetail detail = session.getEntity(OrderDetail.class);
					session.delete(order);
					session.newEntity(detail, () -> new DetailNote("late"));
				}));
		assertTrue(added.getMessage().contains("marked for delete"), added.getMessage());
		final TreeWriteException updated = assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Order.class, session -> {
					session.select(Order.class);
					session.select(OrderDetail.class);
					session.select(DetailNote.class);
					session.next(Order.class);
					final Order order = session.getEntity(Order.class);
					session.next(OrderDetail.class);
					session.next(DetailNote.class);
					final DetailNote note = session.getEntity(DetailNote.class);
					note.text = "changed";
					session.update(note);
					session.delete(order);
				}));
		assertTrue(updated.getMessage().contains("marked for update below"), updated.getMessage());
	}

	@Test
	void aSupplierMustNotUseTheSession() {
		assertThrows(IllegalStateException.class, () -> jdbc.execute(Order.class, session -> session.newEntity(() -> {
			session.newEntity(() -> new Order("inner"));
			return new Order("outer");
		})));
		assertEquals(0, count("orders"));
	}
}
