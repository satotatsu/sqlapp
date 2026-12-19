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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.WriteEntities.OrderLine;

/**
 * Affected-count policy: zero, unknown (SUCCESS_NO_INFO) and more than one row
 * under the default and expect-one policies.
 */
class SqlWriteCountPolicyTest {

	/** Mapped to a table whose Schema key is not enforced by the database. */
	@DbTable("loose")
	public static class Loose {
		public Integer id;
		public String name;

		public Loose(final Integer id, final String name) {
			this.id = id;
			this.name = name;
		}
	}

	private TestDatabase database;
	private Connection connection;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute(
				"CREATE TABLE \"order_line\" (\"order_id\" INT NOT NULL, \"line_no\" INT NOT NULL,"
						+ " \"item\" VARCHAR(20), \"qty\" INT, PRIMARY KEY (\"order_id\", \"line_no\"))",
				"CREATE TABLE \"loose\" (\"id\" INT, \"name\" VARCHAR(20))",
				"INSERT INTO \"loose\" VALUES (1, 'a'), (1, 'b')");
		connection = database.rawConnection();
		connection.setAutoCommit(false);
	}

	@AfterEach
	void tearDown() throws Exception {
		connection.rollback();
		connection.close();
		database.shutdown();
	}

	private static Table loose() {
		final Table table = new Table("loose");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(20));
		table.setPrimaryKey("pk_loose", table.getColumns().get("id"));
		return table;
	}

	private SqlappJdbcClient client(final Connection target) {
		return SqlappJdbcClient.builder(target).schema(WriteFixture.orderLine(), loose())
				.register(OrderLine.class, Loose.class).build();
	}

	/** Connection whose batches report SUCCESS_NO_INFO for every entry. */
	private static Connection noInfo(final Connection target) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					final Object result = invoke(method, target, args);
					if (result instanceof PreparedStatement statement) {
						return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
								new Class<?>[] { PreparedStatement.class }, (p, m, a) -> {
									final Object r = invoke(m, statement, a);
									if (m.getName().equals("executeBatch")) {
										final int[] counts = new int[((int[]) r).length];
										Arrays.fill(counts, Statement.SUCCESS_NO_INFO);
										return counts;
									}
									return r;
								});
					}
					return result;
				});
	}

	private static Object invoke(final java.lang.reflect.Method method, final Object target, final Object[] args)
			throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (final InvocationTargetException e) {
			throw e.getCause();
		}
	}

	@Test
	void zeroIsReportedByDefaultAndFailsExpectOne() {
		final SqlappJdbcClient jdbc = client(connection);
		final WriteResult<OrderLine> zero = jdbc.delete(new OrderLine(1, 1, null, null));
		assertEquals(OptionalLong.of(0), zero.getEntries().get(0).affectedCount());
		assertEquals(TransactionOutcome.PENDING, zero.getTransactionOutcome());
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.delete(new OrderLine(1, 1, null, null), WriteOptions.defaults().expectOne()));
		assertEquals(WriteException.Reason.UNEXPECTED_COUNT, e.getReason());
	}

	@Test
	void successNoInfoStaysUnknown() {
		final SqlappJdbcClient jdbc = client(noInfo(connection));
		final WriteResult<OrderLine> result = jdbc
				.batchInsert(List.of(new OrderLine(1, 1, "a", 1), new OrderLine(1, 2, "b", 1)));
		assertEquals(WriteStrategy.JDBC_BATCH, result.getStrategy());
		assertEquals(2, result.getUnknownCountEntries());
		assertEquals(0L, result.getKnownAffectedCount());
		assertFalse(result.getEntries().get(0).isCountKnown());
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.batchUpdate(List.of(new OrderLine(1, 1, "x", 2), new OrderLine(1, 2, "y", 2)),
						WriteOptions.defaults().expectOne()));
		assertEquals(WriteException.Reason.UNEXPECTED_COUNT, e.getReason());
		assertTrue(e.getMessage().contains("unknown number"), e.getMessage());
	}

	@Test
	void moreThanOneRowForAKeyWriteFails() {
		final SqlappJdbcClient jdbc = client(connection);
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.update(new Loose(1, "c")));
		assertEquals(WriteException.Reason.UNEXPECTED_COUNT, e.getReason());
		assertEquals(OptionalLong.of(2), e.getResult().getEntries().get(0).affectedCount());
		assertEquals(TransactionOutcome.PENDING, e.getResult().getTransactionOutcome());
	}
}
