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

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.hsql.Hsql;

class SqlQueryHsqlTest {

	record Employee(int employeeId, String employeeName, Integer departmentId) {
	}

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.hsql();
		database.execute(
				"CREATE TABLE employee (employee_id INT PRIMARY KEY, employee_name VARCHAR(30),"
						+ " department_id INT)",
				"INSERT INTO employee VALUES (1, 'Alice', 10), (2, 'Bob', 10), (3, 'Carol', 20), (4, 'Dave', NULL)");
		jdbc = SqlappJdbcClient.builder(database).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	@Test
	void resolvesDialectAndReads() {
		assertEquals(true, jdbc.dialect() instanceof Hsql);
		final SqlQuery<Employee> query = jdbc.sql("""
				SELECT employee_id, employee_name, department_id FROM employee
				WHERE 1 = 1
				/*if departmentId != null*/ AND department_id = /*departmentId*/0 /*end*/
				ORDER BY employee_id
				""").param("departmentId", 10).query(Employee.class);
		assertEquals(List.of(new Employee(1, "Alice", 10), new Employee(2, "Bob", 10)), query.list());
		assertEquals(2L, query.count());
		try (Stream<Employee> rows = query.stream()) {
			assertEquals(2, rows.count());
		}
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void countSemantics() {
		assertEquals(3L, count("SELECT DISTINCT department_id FROM employee"));
		assertEquals(1L, count("SELECT department_id FROM employee GROUP BY department_id HAVING COUNT(*) > 1"));
		assertEquals(2L, count("SELECT department_id FROM employee WHERE department_id IS NOT NULL"
				+ " UNION SELECT department_id FROM employee WHERE department_id IS NOT NULL"));
		assertEquals(6L, count("SELECT department_id FROM employee WHERE department_id IS NOT NULL"
				+ " UNION ALL SELECT department_id FROM employee WHERE department_id IS NOT NULL"));
		assertEquals(1L, count("SELECT COUNT(*) FROM employee WHERE employee_id < 0"));
		assertEquals(2L, count("SELECT employee_id FROM employee ORDER BY employee_id LIMIT 2"));
		assertEquals(2L, count("SELECT employee_id FROM employee ORDER BY employee_id OFFSET 2 ROWS"));
		assertEquals(4L, count("SELECT employee_id FROM employee ORDER BY employee_id"));
	}

	private long count(final String sql) {
		return jdbc.sql(sql).query(Object.class).count();
	}
}
