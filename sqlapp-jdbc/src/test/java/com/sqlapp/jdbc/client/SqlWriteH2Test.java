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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.NativeUpsertStrategy;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.jdbc.client.WriteEntities.Employee;
import com.sqlapp.jdbc.client.WriteEntities.EmployeeName;
import com.sqlapp.jdbc.client.WriteEntities.EmployeeRecord;
import com.sqlapp.jdbc.client.WriteEntities.OrderLine;

class SqlWriteH2Test {

	record Row(long id, String code, String name, Integer deptId, String note) {
	}

	record Line(int orderId, int lineNo, String item, Integer qty) {
	}

	private TestDatabase database;
	private Catalog catalog;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		catalog = WriteFixture.catalog();
		final SqlappJdbcClient plain = SqlappJdbcClient.builder(database).build();
		WriteFixture.create(database, plain.dialect(), catalog);
		jdbc = client(SqlappJdbcClient.builder(database));
	}

	private SqlappJdbcClient client(final SqlappJdbcClient.Builder builder) {
		return builder.schema(catalog)
				.register(Employee.class, EmployeeRecord.class, EmployeeName.class, OrderLine.class).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private List<Row> rows() {
		return jdbc.sql("SELECT \"id\", \"code\", \"name\", \"dept_id\", \"note\" FROM \"employee\" ORDER BY \"id\"")
				.query(Row.class).list();
	}

	private List<Line> lines() {
		return jdbc.sql("SELECT \"order_id\", \"line_no\", \"item\", \"qty\" FROM \"order_line\""
				+ " ORDER BY \"order_id\", \"line_no\"").query(Line.class).list();
	}

	// ---- insert ----------------------------------------------------------------

	@Test
	void insertWritesGeneratedKeyBackToMutableEntity() {
		final Employee employee = new Employee(null, "E1", "Alice", 10, "x");
		final WriteResult<Employee> result = jdbc.insert(employee);
		assertNotNull(employee.getId());
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals(WriteStrategy.SINGLE_STATEMENT, result.getStrategy());
		assertEquals(1, result.getStatementExecutions());
		assertEquals(OptionalLong.of(1), result.getEntries().get(0).affectedCount());
		assertEquals(Map.of("id", employee.getId()), result.generatedValuesOf(employee));
		assertEquals(List.of(new Row(employee.getId(), "E1", "Alice", 10, "x")), rows());
		assertEquals(database.opened.get(), database.closed.get());
		assertTrue(database.events.containsAll(List.of("setAutoCommit(false)", "commit", "setAutoCommit(true)")));
	}

	@Test
	void insertRecordReturnsGeneratedValuesWithoutMutation() {
		final EmployeeRecord record = new EmployeeRecord(null, "R1", "Rec", null, null);
		final WriteResult<EmployeeRecord> result = jdbc.insert(record);
		assertNull(record.id());
		final Object id = result.generatedValuesOf(record).get("id");
		assertNotNull(id);
		assertEquals(Long.class, id.getClass());
		assertEquals(1, rows().size());
	}

	@Test
	void suppliedGeneratedValueIsRejectedUnlessPreserved() {
		final Employee employee = new Employee(100L, "E1", "Alice", null, null);
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.insert(employee));
		assertEquals(WriteException.Reason.INVALID_INPUT, e.getReason());
		assertTrue(database.preparedSql.isEmpty(), "no DML before validation");
		assertEquals(List.of(), rows());
		jdbc.insert(employee, WriteOptions.defaults().preserveGeneratedValues());
		assertEquals(100L, rows().get(0).id());
	}

	@Test
	void explicitNullDiffersFromDatabaseDefault() {
		jdbc.insert(new Employee(null, "N1", "null note", null, null));
		jdbc.insert(new Employee(null, "N2", "default note", null, null),
				WriteOptions.defaults().useDatabaseDefault("note"));
		jdbc.insert(new Employee(null, "N3", "default when null", null, null),
				WriteOptions.defaults().defaultWhenNull("note"));
		jdbc.insert(new Employee(null, "N4", "value", null, "given"), WriteOptions.defaults().defaultWhenNull("note"));
		final List<Row> rows = rows();
		assertNull(rows.get(0).note());
		assertEquals("n/a", rows.get(1).note());
		assertEquals("n/a", rows.get(2).note());
		assertEquals("given", rows.get(3).note());
	}

	@Test
	void batchInsertAssignsKeysInInputOrder() {
		final List<Employee> employees = List.of(new Employee(null, "B1", "a", 1, null),
				new Employee(null, "B2", "b", 1, null), new Employee(null, "B3", "c", 2, null),
				new Employee(null, "B4", "d", 2, null), new Employee(null, "B5", "e", 3, null));
		final WriteResult<Employee> result = jdbc.batchInsert(employees, WriteOptions.defaults().batchSize(2));
		assertEquals(5, result.getEntries().size());
		assertEquals(5L, result.getKnownAffectedCount());
		final List<Row> rows = rows();
		for (int i = 0; i < employees.size(); i++) {
			assertEquals(rows.get(i).id(), employees.get(i).getId());
			assertEquals(rows.get(i).code(), employees.get(i).getCode());
			assertEquals(i, result.getEntries().get(i).ordinal());
		}
		assertEquals(1, database.preparedSql.stream().filter(s -> s.startsWith("INSERT")).count(),
				"one prepared statement reused across batches");
		if (result.getStrategy() == WriteStrategy.JDBC_BATCH_WITH_GENERATED_KEYS) {
			assertEquals(3, result.getStatementExecutions());
		} else {
			assertEquals(WriteStrategy.PER_ROW_GENERATED_KEYS, result.getStrategy());
			assertEquals(5, result.getStatementExecutions());
		}
	}

	@Test
	void dynamicShapeFlushesOnShapeChangeKeepingOrder() {
		final List<Employee> employees = List.of(new Employee(null, "D1", "a", null, null),
				new Employee(null, "D2", "b", null, "x"), new Employee(null, "D3", "c", null, "y"),
				new Employee(null, "D4", "d", null, null));
		final WriteResult<Employee> result = jdbc.batchInsert(employees,
				WriteOptions.defaults().defaultWhenNull("note"));
		assertEquals(4, result.getEntries().size());
		assertEquals(List.of("n/a", "x", "y", "n/a"), rows().stream().map(Row::note).toList());
		assertEquals(List.of("D1", "D2", "D3", "D4"), rows().stream().map(Row::code).toList());
	}

	@Test
	void batchFailureRollsBackEverything() {
		final List<Employee> employees = List.of(new Employee(null, "F1", "a", null, null),
				new Employee(null, "F2", "b", null, null), new Employee(null, "F1", "duplicate", null, null));
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.batchInsert(employees));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertTrue(database.events.contains("rollback"));
		assertEquals(List.of(), rows());
		assertEquals(database.opened.get(), database.closed.get());
	}

	// ---- update / delete -------------------------------------------------------

	@Test
	void updateIsFullStateAndZeroCountIsReported() {
		final Employee employee = new Employee(null, "U1", "Alice", 10, "x");
		jdbc.insert(employee);
		employee.setName("Alicia");
		employee.setDeptId(null);
		final WriteResult<Employee> updated = jdbc.update(employee);
		assertEquals(1L, updated.getKnownAffectedCount());
		assertEquals(List.of("id"), updated.getMatchKey());
		assertEquals(new Row(employee.getId(), "U1", "Alicia", null, "x"), rows().get(0));

		final Employee missing = new Employee(999L, "ZZ", "nobody", null, null);
		final WriteResult<Employee> zero = jdbc.update(missing);
		assertEquals(OptionalLong.of(0), zero.getEntries().get(0).affectedCount());
		assertEquals(TransactionOutcome.COMMITTED, zero.getTransactionOutcome());
		assertTrue(zero.getDiagnostics().stream().anyMatch(d -> d.contains("unchanged row")));
	}

	@Test
	void expectOneFailsAndRollsBackEarlierInputs() {
		final Employee first = new Employee(null, "X1", "a", null, null);
		jdbc.insert(first);
		first.setName("changed");
		final Employee missing = new Employee(999L, "ZZ", "nobody", null, null);
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.batchUpdate(List.of(first, missing), WriteOptions.defaults().expectOne()));
		assertEquals(WriteException.Reason.UNEXPECTED_COUNT, e.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertEquals(2, e.getResult().getEntries().size());
		assertEquals("a", rows().get(0).name());
	}

	@Test
	void updateColumnsWritesOnlySelectedProperties() {
		final Employee employee = new Employee(null, "C1", "Alice", 10, "x");
		jdbc.insert(employee);
		final Employee patch = new Employee(employee.getId(), null, null, null, null);
		patch.setName("Renamed");
		jdbc.updateColumns(patch, "name");
		assertEquals(new Row(employee.getId(), "C1", "Renamed", 10, "x"), rows().get(0));
		jdbc.updateColumns(patch, "deptId");
		assertNull(rows().get(0).deptId(), "explicit null is written");

		assertEquals(WriteException.Reason.INVALID_INPUT,
				assertThrows(WriteException.class, () -> jdbc.updateColumns(patch, "id")).getReason());
		assertEquals(WriteException.Reason.INVALID_INPUT,
				assertThrows(WriteException.class, () -> jdbc.updateColumns(patch, "unknown")).getReason());
		assertEquals(WriteException.Reason.INVALID_INPUT,
				assertThrows(WriteException.class, () -> jdbc.updateColumns(patch)).getReason());
	}

	@Test
	void partialMappingRejectsFullUpdateButAllowsExplicitColumns() {
		final Employee employee = new Employee(null, "P1", "Alice", 10, "keep");
		jdbc.insert(employee);
		final EmployeeName name = new EmployeeName();
		name.id = employee.getId();
		name.code = "P1";
		name.displayName = "Bob";
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.update(name));
		assertEquals(WriteException.Reason.INVALID_INPUT, e.getReason());
		assertTrue(e.getMessage().contains("note"), e.getMessage());
		jdbc.updateColumns(name, "displayName");
		assertEquals(new Row(employee.getId(), "P1", "Bob", 10, "keep"), rows().get(0));
	}

	@Test
	void compositeKeyUpdateAndDelete() {
		jdbc.batchInsert(
				List.of(new OrderLine(1, 1, "pen", 2), new OrderLine(1, 2, "ink", 1), new OrderLine(2, 1, "pad", 5)));
		final WriteResult<OrderLine> updated = jdbc.update(new OrderLine(1, 2, "ink", 3));
		assertEquals(List.of("order_id", "line_no"), updated.getMatchKey());
		assertEquals(1L, updated.getKnownAffectedCount());
		final WriteResult<OrderLine> deleted = jdbc.delete(new OrderLine(1, 1, null, null));
		assertEquals(1L, deleted.getKnownAffectedCount());
		assertEquals(List.of(new Line(1, 2, "ink", 3), new Line(2, 1, "pad", 5)), lines());
		assertEquals(0L, jdbc.delete(new OrderLine(9, 9, null, null)).getKnownAffectedCount());
	}

	@Test
	void nullKeyFailsBeforeDml() {
		final Employee employee = new Employee(null, "K1", "a", null, null);
		database.preparedSql.clear();
		assertEquals(WriteException.Reason.INVALID_INPUT,
				assertThrows(WriteException.class, () -> jdbc.update(employee)).getReason());
		assertEquals(WriteException.Reason.INVALID_INPUT,
				assertThrows(WriteException.class, () -> jdbc.delete(employee)).getReason());
		assertTrue(database.preparedSql.isEmpty());
	}

	// ---- merge -----------------------------------------------------------------

	@Test
	void mergeInsertsThenUpdatesWithCompositePrimaryKey() {
		final WriteResult<OrderLine> inserted = jdbc.merge(new OrderLine(5, 1, "pen", 1));
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, inserted.getUpsertStrategy());
		assertEquals(List.of("order_id", "line_no"), inserted.getMatchKey());
		final WriteResult<OrderLine> updated = jdbc.merge(new OrderLine(5, 1, "pencil", 4));
		assertEquals(1L, updated.getKnownAffectedCount());
		assertEquals(List.of(new Line(5, 1, "pencil", 4)), lines());
		assertTrue(database.preparedSql.stream().anyMatch(s -> s.startsWith("MERGE INTO")));
		assertFalse(
				database.preparedSql.stream()
						.anyMatch(s -> s.startsWith("SELECT") && s.contains("order_line") && !s.contains("ORDER BY")),
				"no SELECT-then-INSERT");
	}

	@Test
	void batchMergeMixesInsertAndUpdateBranches() {
		jdbc.insert(new OrderLine(1, 1, "old", 1));
		final WriteResult<OrderLine> result = jdbc
				.batchMerge(List.of(new OrderLine(1, 1, "new", 2), new OrderLine(1, 2, "added", 3)));
		assertEquals(2, result.getEntries().size());
		assertEquals(List.of(new Line(1, 1, "new", 2), new Line(1, 2, "added", 3)), lines());
	}

	@Test
	void mergeOnExplicitUniqueKeyKeepsGeneratedPrimaryKey() {
		final Employee employee = new Employee(null, "M1", "Alice", 1, "x");
		jdbc.insert(employee);
		final Long id = employee.getId();
		final Employee byCode = new Employee(null, "M1", "Alice B", 2, "y");
		final WriteResult<Employee> result = jdbc.merge(byCode, WriteOptions.defaults().matchKey("code"));
		assertEquals(List.of("code"), result.getMatchKey());
		assertEquals(List.of(new Row(id, "M1", "Alice B", 2, "y")), rows());
		jdbc.merge(new Employee(null, "M2", "New", null, null), WriteOptions.defaults().matchKey("code"));
		assertEquals(2, rows().size());
	}

	@Test
	void mergeRejectsNullMatchKey() {
		final WriteException identity = assertThrows(WriteException.class,
				() -> jdbc.merge(new Employee(null, "M1", "a", null, null)));
		assertEquals(WriteException.Reason.INVALID_INPUT, identity.getReason());
		assertTrue(identity.getMessage().contains("use insert"), identity.getMessage());
		final WriteException code = assertThrows(WriteException.class,
				() -> jdbc.merge(new Employee(null, null, "a", null, null), WriteOptions.defaults().matchKey("code")));
		assertEquals(WriteException.Reason.INVALID_INPUT, code.getReason());
		final WriteException notUnique = assertThrows(WriteException.class,
				() -> jdbc.merge(new Employee(null, "M1", "a", null, null), WriteOptions.defaults().matchKey("name")));
		assertEquals(WriteException.Reason.UNSUPPORTED, notUnique.getReason());
		assertEquals(List.of(), rows());
	}

	@Test
	void unsupportedUpsertDialectsFailWithoutFallback() {
		for (final Dialect dialect : List.of(DialectResolver.getInstance().getDialect("H2", 1, 4),
				DialectResolver.getInstance().getDialect("PostgreSQL", 9, 4))) {
			database.preparedSql.clear();
			final SqlappJdbcClient refused = client(SqlappJdbcClient.builder(database).dialect(dialect));
			final WriteException e = assertThrows(WriteException.class,
					() -> refused.merge(new OrderLine(1, 1, "x", 1)));
			assertEquals(WriteException.Reason.UNSUPPORTED, e.getReason(), dialect.toString());
			assertTrue(e.getMessage().contains("no verified native UPSERT"), e.getMessage());
			assertTrue(database.preparedSql.isEmpty(), "no statement for " + dialect);
		}
		assertEquals(List.of(), lines());
	}

	@Test
	void mysqlUpsertRefusesTablesWithSeveralUniqueKeys() {
		final SqlappJdbcClient mysql = client(
				SqlappJdbcClient.builder(database).dialect(DialectResolver.getInstance().getDialect("MySQL", 8, 0)));
		database.preparedSql.clear();
		final WriteException e = assertThrows(WriteException.class,
				() -> mysql.merge(new Employee(1L, "M1", "a", null, null)));
		assertEquals(WriteException.Reason.UNSUPPORTED, e.getReason());
		assertTrue(e.getMessage().contains("matches any"), e.getMessage());
		assertTrue(database.preparedSql.isEmpty());
	}

	// ---- transactions ----------------------------------------------------------

	@Test
	void borrowedConnectionRequiresTransactionAndStaysPending() throws Exception {
		try (Connection connection = database.rawConnection()) {
			final SqlappJdbcClient borrowed = client(SqlappJdbcClient.builder(connection));
			final WriteException e = assertThrows(WriteException.class,
					() -> borrowed.insert(new Employee(null, "T1", "a", null, null)));
			assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason());
			connection.setAutoCommit(false);
			final WriteResult<Employee> result = borrowed.insert(new Employee(null, "T1", "a", null, null));
			assertEquals(TransactionOutcome.PENDING, result.getTransactionOutcome());
			assertEquals(List.of(), rows(), "not visible before the caller commits");
			final WriteException failed = assertThrows(WriteException.class,
					() -> borrowed.insert(new Employee(null, "T1", "duplicate", null, null)));
			assertEquals(TransactionOutcome.PENDING, failed.getResult().getTransactionOutcome());
			assertTrue(failed.getMessage().contains("caller must roll back"), failed.getMessage());
			connection.rollback();
			assertFalse(connection.getAutoCommit());
		}
		assertEquals(List.of(), rows());
	}

	// ---- mapping validation
	// ------------------------------------------------------

	public static class NoTable {
		public Long id;
	}

	public static class UnknownColumn {
		public Long id;
		public String code;
		public String missing;
	}

	@DbTable("employee")
	public static class WrongId {
		public Long id;
		@DbId
		public String code;
	}

	@DbTable("order_line")
	public static class PartialKey {
		public Integer orderId;
		public String item;
	}

	@Test
	void mappingErrorsAreReportedAtBuild() {
		assertMapping(NoTable.class, "No registered Schema table");
		assertMapping(UnknownColumnInEmployee.class, "has no column");
		assertMapping(WrongId.class, "primary key");
		assertMapping(PartialKey.class, "part of the primary key");
		assertThrows(MappingException.class, () -> jdbc.insert(new Object()));
	}

	@DbTable("employee")
	public static class UnknownColumnInEmployee extends UnknownColumn {
	}

	private void assertMapping(final Class<?> type, final String message) {
		final MappingException e = assertThrows(MappingException.class,
				() -> SqlappJdbcClient.builder(database).schema(catalog).register(type).build());
		assertTrue(e.getMessage().contains(message), e.getMessage());
	}
}
