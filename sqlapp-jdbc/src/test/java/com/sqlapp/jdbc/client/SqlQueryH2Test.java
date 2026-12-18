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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SqlQueryH2Test {

	record EmployeeSummary(int employeeId, String employeeName) {
	}

	record EmployeeRow(Integer employeeId, String employeeName, Integer departmentId, BigDecimal salary,
			LocalDate hired) {
	}

	public static class EmployeeBean {
		private int employeeId;
		private String employeeName;
		public Integer departmentId;

		public int getEmployeeId() {
			return employeeId;
		}

		public void setEmployeeId(final int employeeId) {
			this.employeeId = employeeId;
		}

		public String getEmployeeName() {
			return employeeName;
		}

		public void setEmployeeName(final String employeeName) {
			this.employeeName = employeeName;
		}
	}

	record PrimitiveDepartment(int departmentId) {
	}

	record IdAndCode(int id, String code) {
	}

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE TABLE department (department_id INT PRIMARY KEY, name VARCHAR(30))",
				"CREATE TABLE employee (employee_id INT PRIMARY KEY, employee_name VARCHAR(30),"
						+ " department_id INT, salary DECIMAL(10,2), hired DATE)",
				"INSERT INTO department VALUES (10, 'Sales'), (20, 'Dev'), (30, 'Empty')",
				"INSERT INTO employee VALUES (1, 'Alice', 10, 100.50, DATE '2020-01-02'),"
						+ " (2, 'Bob', 10, 200.00, DATE '2021-03-04'), (3, 'Carol', 20, 300.00, NULL),"
						+ " (4, 'Dave', NULL, NULL, NULL)");
		jdbc = SqlappJdbcClient.builder(database).resourceRoot("sql").build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private static final String SEARCH = """
			SELECT employee_id, employee_name
			FROM employee
			WHERE 1 = 1
			/*if departmentId != null*/
			  AND department_id = /*departmentId*/0
			/*end*/
			ORDER BY employee_id
			""";

	@Test
	void listMapsRecordsWithConditionalTemplate() {
		final SqlQuery<EmployeeSummary> query = jdbc.sql(SEARCH).param("departmentId", 10)
				.query(EmployeeSummary.class);
		assertEquals(List.of(new EmployeeSummary(1, "Alice"), new EmployeeSummary(2, "Bob")), query.list());
		final List<EmployeeSummary> all = jdbc.sql(SEARCH).param("departmentId", null).query(EmployeeSummary.class)
				.list();
		assertEquals(4, all.size());
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void emptyListForNoRows() {
		assertEquals(List.of(), jdbc.sql(SEARCH).param("departmentId", 99).query(EmployeeSummary.class).list());
	}

	@Test
	void mapsNullsConversionsAndPojos() {
		final List<EmployeeRow> rows = jdbc
				.sql("SELECT employee_id, employee_name, department_id, salary, hired FROM employee ORDER BY 1")
				.query(EmployeeRow.class).list();
		assertEquals(new EmployeeRow(1, "Alice", 10, new BigDecimal("100.50"), LocalDate.of(2020, 1, 2)),
				rows.get(0));
		assertEquals(new EmployeeRow(4, "Dave", null, null, null), rows.get(3));

		final List<EmployeeBean> beans = jdbc
				.sql("SELECT employee_id, employee_name, department_id FROM employee ORDER BY 1")
				.query(EmployeeBean.class).list();
		assertEquals("Bob", beans.get(1).getEmployeeName());
		assertEquals(10, beans.get(1).departmentId);
		assertNull(beans.get(3).departmentId);
	}

	@Test
	void sqlNullToPrimitiveFails() {
		final ResultMappingException failure = assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT department_id FROM employee WHERE employee_id = 4")
						.query(PrimitiveDepartment.class).single());
		assertTrue(failure.getMessage().contains("primitive"), failure.getMessage());
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void scalarResults() {
		assertEquals(List.of("Alice", "Bob"),
				jdbc.sql("SELECT employee_name FROM employee WHERE department_id = /*d*/0 ORDER BY 1").param("d", 10)
						.query(String.class).list());
		assertEquals(4L, jdbc.sql("SELECT COUNT(*) FROM employee").query(Long.class).single());
		assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT employee_id, employee_name FROM employee").query(String.class).list());
	}

	@Test
	void aliasesExplicitMappingsAndCollisions() {
		assertEquals(new IdAndCode(1, "Alice"),
				jdbc.sql("SELECT employee_id AS id, employee_name AS code FROM employee WHERE employee_id = 1")
						.query(IdAndCode.class).single());
		assertEquals(new IdAndCode(1, "Alice"),
				jdbc.sql("SELECT employee_id, employee_name FROM employee WHERE employee_id = 1")
						.mapColumn("employee_id", "id").mapColumn("employee_name", "code").query(IdAndCode.class)
						.single());
		// Both columns map to the same component by convention.
		assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT employee_id AS id, department_id AS ID_ FROM employee").query(IdAndCode.class)
						.list());
		// Duplicate labels fail.
		assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT employee_id AS id, employee_name AS id FROM employee").query(IdAndCode.class)
						.list());
		// Missing component fails with the available columns.
		final ResultMappingException missing = assertThrows(ResultMappingException.class,
				() -> jdbc.sql("SELECT employee_id AS id FROM employee").query(IdAndCode.class).list());
		assertTrue(missing.getMessage().contains("[code]"), missing.getMessage());
		// Extra columns are ignored; excluded bean properties need no column.
		final EmployeeBean bean = jdbc
				.sql("SELECT employee_id, employee_name, salary FROM employee WHERE employee_id = 2")
				.excludeProperty("departmentId").query(EmployeeBean.class).single();
		assertEquals(2, bean.getEmployeeId());
	}

	@Test
	void cardinality() {
		final SqlQuery<String> byId = jdbc.sql("SELECT employee_name FROM employee WHERE employee_id = /*id*/0")
				.param("id", 1).query(String.class);
		assertEquals(Optional.of("Alice"), byId.optional());
		assertEquals("Alice", byId.single());
		final SqlQuery<String> none = jdbc.sql("SELECT employee_name FROM employee WHERE employee_id = 99")
				.query(String.class);
		assertEquals(Optional.empty(), none.optional());
		assertThrows(IncorrectResultSizeException.class, none::single);
		final SqlQuery<String> many = jdbc.sql("SELECT employee_name FROM employee").query(String.class);
		assertThrows(IncorrectResultSizeException.class, many::optional);
		assertThrows(IncorrectResultSizeException.class, many::single);
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void missingParametersFailWithResourceIdentity() {
		final SqlTemplateException failure = assertThrows(SqlTemplateException.class,
				() -> jdbc.sqlResource("employee/search.sql").query(EmployeeSummary.class).list());
		assertEquals(List.of("departmentId"), failure.getMissingParameters());
		assertEquals("resource:employee/search.sql", failure.getSourceIdentity());
		assertThrows(SqlTemplateException.class, () -> jdbc.sql(SEARCH).query(EmployeeSummary.class).count());
	}

	@Test
	void missingResourceFails() {
		final SqlTemplateException failure = assertThrows(SqlTemplateException.class,
				() -> jdbc.sqlResource("employee/missing.sql").query(EmployeeSummary.class).list());
		assertTrue(failure.getMessage().contains("sql/employee/missing.sql"), failure.getMessage());
	}

	@Test
	void parameterSnapshotIsFrozenAtDefinition() {
		final List<Integer> ids = new ArrayList<>(List.of(1, 2));
		final SqlStatement statement = jdbc
				.sql("SELECT employee_name FROM employee WHERE employee_id IN /*ids*/(0) ORDER BY 1").param("ids", ids);
		final SqlQuery<String> query = statement.query(String.class);
		ids.add(3);
		statement.param("ids", List.of(4));
		assertEquals(List.of("Alice", "Bob"), query.list());
		assertEquals(2L, query.count());
		assertEquals(List.of("Dave"), statement.query(String.class).list());
	}

	@Test
	void suppliersAreEvaluatedPerCall() {
		final AtomicInteger calls = new AtomicInteger();
		final SqlQuery<String> query = jdbc.sql("SELECT employee_name FROM employee WHERE employee_id = /*id*/0")
				.paramSupplier("id", () -> calls.incrementAndGet()).query(String.class);
		assertEquals("Alice", query.single());
		assertEquals("Bob", query.single());
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.sql("SELECT 1").param("in", new java.io.ByteArrayInputStream(new byte[0])));
	}

	@Test
	void prepareRedactsValuesAndExecutesNothing() {
		final int before = database.opened.get();
		final PreparedSql prepared = jdbc.sqlResource("employee/search.sql").param("departmentId", 10)
				.query(EmployeeSummary.class).prepare();
		assertEquals("resource:employee/search.sql", prepared.sourceIdentity());
		assertTrue(prepared.sql().contains("department_id = ?"), prepared.sql());
		assertEquals(1, prepared.binds().size());
		assertEquals("departmentId", prepared.binds().get(0).name());
		assertEquals(PreparedBind.REDACTED, prepared.binds().get(0).value());
		assertTrue(prepared.diagnostics().stream().anyMatch(d -> d.contains("employeeId")));
		assertEquals("10", jdbc.sql(SEARCH).param("departmentId", 10).prepare(true).binds().get(0).value());
		// Only the first call may open a connection, to resolve the dialect.
		assertTrue(database.opened.get() - before <= 1);
	}

	@Test
	void resourcesAndExplicitCounts() {
		final SqlQuery<EmployeeSummary> query = jdbc.sqlResource("employee/search.sql").param("departmentId", 10)
				.param("unused", "allowed").query(EmployeeSummary.class);
		assertEquals(2, query.list().size());
		assertEquals(2L, query.count());
		final SqlQuery<EmployeeSummary> resourceCounted = query.countSqlResource("employee/search-count.sql");
		assertEquals(2L, resourceCounted.count());
		assertEquals(PreparedCountSql.Origin.EXPLICIT_RESOURCE, resourceCounted.prepareCount().origin());
		final SqlQuery<EmployeeSummary> textCounted = query.countSql(
				"SELECT COUNT(*) FROM employee WHERE department_id = /*departmentId*/0 OR department_id IS NULL");
		assertEquals(3L, textCounted.count(), "explicit count SQL takes precedence");
		assertEquals(2, textCounted.list().size(), "list keeps the search SQL");
		assertEquals(2L, query.count(), "the original definition is unchanged");
		assertThrows(SqlTemplateException.class,
				() -> query.countSql("SELECT COUNT(*) FROM employee WHERE department_id = /*other*/0").count());
	}

	@Test
	void reuseListCountListWithoutMutation() {
		final SqlQuery<EmployeeSummary> query = jdbc.sql(SEARCH).param("departmentId", null)
				.query(EmployeeSummary.class);
		assertEquals(4L, query.count());
		assertEquals(4, query.list().size());
		assertEquals(4L, query.count());
		assertEquals(4, query.list().size());
		try (var rows = query.stream()) {
			assertEquals(4L, rows.count());
		}
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void automaticCountSemantics() {
		assertEquals(0L, count("SELECT employee_id FROM employee WHERE employee_id > 100"));
		assertEquals(3L, count("SELECT DISTINCT department_id FROM employee"));
		assertEquals(1L, count("SELECT department_id, COUNT(*) c FROM employee GROUP BY department_id HAVING COUNT(*) > 1"));
		assertEquals(3L, count("SELECT e.employee_id, d.name FROM employee e JOIN department d"
				+ " ON e.department_id = d.department_id"));
		assertEquals(2L, count("SELECT department_id FROM employee WHERE department_id IS NOT NULL"
				+ " UNION SELECT department_id FROM department WHERE department_id < 30"));
		assertEquals(5L, count("SELECT department_id FROM employee WHERE department_id IS NOT NULL"
				+ " UNION ALL SELECT department_id FROM department WHERE department_id < 30"));
		assertEquals(1L, count("SELECT COUNT(*) FROM employee WHERE employee_id > 100"),
				"a scalar aggregate has one row even when its value is zero");
		assertEquals(2L, count("SELECT employee_id FROM employee ORDER BY employee_id LIMIT 2"),
				"explicit limits are preserved");
		assertEquals(1L, count("SELECT employee_id FROM employee ORDER BY employee_id OFFSET 3 ROWS"));
		assertEquals(4L, count("SELECT 'ORDER BY ; UNION' AS label, employee_id -- ORDER BY x\nFROM employee"
				+ " /* LIMIT 1 */ ORDER BY employee_id;"));
	}

	private long count(final String sql) {
		return jdbc.sql(sql).query(Object.class).count();
	}

	@Test
	void countBindOrderAndOrderByWithBinds() {
		final SqlQuery<Integer> query = jdbc.sql("""
				SELECT employee_id FROM employee
				WHERE department_id = /*dept*/0 OR employee_id = /*id*/0
				ORDER BY CASE WHEN employee_id = /*first*/0 THEN 0 ELSE 1 END, employee_id
				""").param("dept", 20).param("id", 4).param("first", 4).query(Integer.class);
		assertEquals(List.of(4, 3), query.list());
		assertEquals(2L, query.count());
		final PreparedCountSql prepared = query.prepareCount(true);
		assertEquals(PreparedCountSql.Origin.AUTOMATIC, prepared.origin());
		assertEquals(List.of("20", "4", "4"), prepared.binds().stream().map(PreparedBind::value).toList());
		assertEquals(com.sqlapp.jdbc.sql.count.CountSqlStrategy.DERIVED_TABLE_ORDER_BY_RETAINED,
				prepared.conversionStrategy());
	}

	@Test
	void unsupportedConversionFailsBeforeExecutionWithGuidance() {
		final SqlQuery<Integer> query = jdbc.sql("WITH x AS (SELECT employee_id FROM employee) SELECT * FROM x")
				.query(Integer.class);
		final CountQueryException failure = assertThrows(CountQueryException.class, query::count);
		assertEquals(com.sqlapp.jdbc.sql.count.UnsupportedCountStructure.COMMON_TABLE_EXPRESSION,
				failure.getStructure());
		assertTrue(failure.getMessage().contains("countSql"), failure.getMessage());
		assertEquals(4L, query.countSql("SELECT COUNT(*) FROM employee").count(), "explicit override recovers");
		assertFalse(query.list().isEmpty());
	}

	@Test
	void countDoesNotInvokeTheRowMapper() {
		final AtomicInteger mapped = new AtomicInteger();
		final SqlQuery<Integer> query = jdbc.sql("SELECT employee_id FROM employee").query((rs, row) -> {
			mapped.incrementAndGet();
			return rs.getInt(1);
		});
		assertEquals(4L, query.count());
		assertEquals(0, mapped.get());
	}

	@Test
	void countValidatesExactLongResults() {
		assertEquals(3_000_000_000L,
				jdbc.sql("SELECT employee_id FROM employee").query(Integer.class)
						.countSql("SELECT CAST(3000000000 AS BIGINT)").count(),
				"counts above int range");
		final SqlQuery<Integer> base = jdbc.sql("SELECT employee_id FROM employee").query(Integer.class);
		for (final String invalid : new String[] { "SELECT CAST(NULL AS BIGINT)", "SELECT -1", "SELECT 1.5",
				"SELECT 1, 2", "SELECT 1 FROM employee WHERE 1 = 0", "SELECT 1 FROM employee",
				"SELECT 'x'", "SELECT CAST(99999999999999999999 AS DECIMAL(30,0))" }) {
			assertThrows(CountQueryException.class, () -> base.countSql(invalid).count(), invalid);
		}
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void serverErrorsRemainVisible() {
		final SqlappJdbcException failure = assertThrows(SqlappJdbcException.class,
				() -> jdbc.sql("SELECT no_such_column FROM employee").query(Integer.class).count());
		assertTrue(failure.getCause() instanceof java.sql.SQLException);
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void clientDoesNotTouchTheDatabaseOnCreation() {
		final int before = database.opened.get();
		SqlappJdbcClient.builder(database).build().sql("SELECT 1").param("x", Map.of()).query(Integer.class);
		assertEquals(before, database.opened.get());
	}
}
