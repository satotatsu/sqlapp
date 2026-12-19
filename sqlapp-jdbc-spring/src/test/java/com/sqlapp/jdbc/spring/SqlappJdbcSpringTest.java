/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc-spring.
 *
 * sqlapp-jdbc-spring is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc-spring is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc-spring.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */


package com.sqlapp.jdbc.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.SqlappJdbcClient;
import com.sqlapp.jdbc.client.TransactionOutcome;
import com.sqlapp.jdbc.client.WriteException;
import com.sqlapp.jdbc.client.WriteResult;

class SqlappJdbcSpringTest {

	public record Item(Integer id, String name) {
	}

	private DriverManagerDataSource dataSource;
	private JdbcTemplate template;
	private TransactionTemplate transaction;
	private SqlappJdbcClient jdbc;

	private static Table item() {
		final Table table = new Table("item");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(20));
		table.setPrimaryKey("pk_item", table.getColumns().get("id"));
		return table;
	}

	@BeforeEach
	void setUp() {
		dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "SA", "");
		template = new JdbcTemplate(dataSource);
		template.execute("CREATE TABLE \"item\" (\"id\" INT PRIMARY KEY, \"name\" VARCHAR(20))");
		transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
		jdbc = SqlappJdbcSpring.builder(dataSource).schema(item()).register(Item.class).build();
	}

	private List<String> names() {
		return template.queryForList("SELECT \"name\" FROM \"item\" ORDER BY \"id\"", String.class);
	}

	@Test
	void writeRequiresAnActiveTransaction() {
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.insert(new Item(1, "a")));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason());
		assertTrue(e.getMessage().contains("@Transactional"), e.getMessage());
		transaction.setReadOnly(true);
		final WriteException readOnly = assertThrows(WriteException.class,
				() -> transaction.executeWithoutResult(status -> jdbc.insert(new Item(1, "a"))));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, readOnly.getReason());
		assertEquals(List.of(), names());
	}

	@Test
	void aTransactionOfAnotherDataSourceIsNotEnoughForAWrite() {
		final DriverManagerDataSource other = new DriverManagerDataSource(
				"jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "SA", "");
		final TransactionTemplate otherTransaction = new TransactionTemplate(new DataSourceTransactionManager(other));
		final WriteException direct = assertThrows(WriteException.class,
				() -> otherTransaction.executeWithoutResult(status -> jdbc.insert(new Item(1, "a"))));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, direct.getReason());
		final WriteException afterRead = assertThrows(WriteException.class,
				() -> otherTransaction.executeWithoutResult(status -> {
					// The read binds a connection that no transaction manager commits.
					template.queryForList("SELECT 1");
					jdbc.insert(new Item(1, "a"));
				}));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, afterRead.getReason());
		assertEquals(List.of(), names());
	}

	@Test
	void writesParticipateAndSpringCommits() {
		final WriteResult<Item> result = transaction.execute(status -> {
			final WriteResult<Item> inserted = jdbc.insert(new Item(1, "a"));
			jdbc.update(new Item(1, "b"));
			assertEquals(List.of("b"), template.queryForList("SELECT \"name\" FROM \"item\"", String.class),
					"same connection and transaction as JdbcTemplate");
			return inserted;
		});
		assertEquals(TransactionOutcome.PENDING, result.getTransactionOutcome());
		assertEquals(List.of("b"), names());
	}

	@Test
	void springRollbackRulesApply() {
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
			jdbc.insert(new Item(1, "a"));
			throw new IllegalStateException("business failure");
		}));
		assertEquals(List.of(), names());
		final DuplicateKeyException duplicate = assertThrows(DuplicateKeyException.class,
				() -> transaction.executeWithoutResult(status -> {
					jdbc.insert(new Item(2, "b"));
					jdbc.insert(new Item(2, "duplicate"));
				}));
		final WriteException original = (WriteException) Arrays.stream(duplicate.getSuppressed())
				.filter(WriteException.class::isInstance).findFirst().orElseThrow();
		assertEquals(TransactionOutcome.PENDING, original.getResult().getTransactionOutcome());
		assertNotNull(duplicate.getCause());
		assertEquals(List.of(), names(), "Spring rolled back the earlier insert");
	}

	@Test
	void streamIsConsumedAndClosedInsideTheTransaction() {
		template.update("INSERT INTO \"item\" VALUES (1, 'a'), (2, 'b'), (3, 'c')");
		transaction.executeWithoutResult(status -> {
			final var bound = DataSourceUtils.getConnection(dataSource);
			try (Stream<Item> items = jdbc.sql("SELECT \"id\", \"name\" FROM \"item\" ORDER BY \"id\"")
					.query(Item.class).stream()) {
				assertEquals(List.of(new Item(1, "a"), new Item(2, "b")), items.limit(2).toList());
			}
			assertSame(bound, DataSourceUtils.getConnection(dataSource));
			try {
				assertTrue(!bound.isClosed(), "the transaction's connection stays open after stream close");
			} catch (final java.sql.SQLException e) {
				throw new AssertionError(e);
			}
			DataSourceUtils.releaseConnection(bound, dataSource);
			DataSourceUtils.releaseConnection(bound, dataSource);
		});
	}

	@Test
	void readsWorkWithoutATransaction() {
		template.update("INSERT INTO \"item\" VALUES (1, 'a')");
		assertEquals(List.of(new Item(1, "a")),
				jdbc.sql("SELECT \"id\", \"name\" FROM \"item\"").query(Item.class).list());
		assertEquals(1L, jdbc.sql("SELECT \"id\" FROM \"item\"").query(Integer.class).count());
	}

	@Test
	void sqlFailuresOutsideWritesAreTranslated() {
		final RuntimeException e = assertThrows(RuntimeException.class,
				() -> jdbc.sql("SELECT nope FROM \"item\"").query(Integer.class).list());
		assertInstanceOf(org.springframework.dao.DataAccessException.class, e);
	}
}
