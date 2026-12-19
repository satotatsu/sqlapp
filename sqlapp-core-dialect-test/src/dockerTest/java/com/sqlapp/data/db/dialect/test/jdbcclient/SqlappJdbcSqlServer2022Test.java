/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.jdbc.client.EntityMapping;
import com.sqlapp.jdbc.client.SchemaDeclaration;
import com.sqlapp.jdbc.client.SqlappJdbcClient;
import com.sqlapp.jdbc.client.WriteException;
import com.sqlapp.jdbc.client.WriteOptions;

class SqlappJdbcSqlServer2022Test extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense()));
	}

	private static final WriteOptions PRESERVE = WriteOptions.defaults().preserveGeneratedValues();

	/** The server rejects an explicit value when the setting is OFF. */
	private void assertSettingIsOff(final Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			final SQLException e = assertThrows(SQLException.class, () -> statement
					.execute("INSERT INTO JC_EMP (ID, CODE, DEPT_ID) VALUES (9999, 'OFF', 1)"));
			assertEquals(544, e.getErrorCode(), e.getMessage());
		}
	}

	@Test
	void settingIsOffAfterSuccessAndFailure() throws SQLException {
		client.insert(new Emp(6001L, "I1", "a"), PRESERVE);
		try (Connection connection = dataSource.getConnection()) {
			assertSettingIsOff(connection);
		}
		assertThrows(WriteException.class, () -> client.insert(new Emp(6002L, "I1", "duplicate code"), PRESERVE));
		try (Connection connection = dataSource.getConnection()) {
			assertSettingIsOff(connection);
		}
		client.insert(new Emp(null, "I2", "generated"));
	}

	/**
	 * Only the root uses a server cursor, and it is static: updating the ORDER BY
	 * column during the traversal does not return a root again.
	 */
	@Test
	void treeTraversalUsesOneStaticServerCursorForTheRoot() throws SQLException {
		final Catalog catalog = (Catalog) SchemaDeclaration.builder().declare(Dept.class, Emp.class)
				.database("Microsoft SQL Server", 16, 0).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile()
				.candidate();
		try (Connection connection = dataSource.getConnection()) {
			connection.setAutoCommit(false);
			try (Statement statement = connection.createStatement()) {
				statement.execute("CREATE INDEX IX_TMP_DEPT_NAME ON JC_DEPT (NAME)");
			}
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).schema(catalog)
					.register(Emp.class).register(EntityMapping.of(Dept.class).child(Emp.class)).build();
			borrowed.execute(Dept.class, session -> {
				for (int i = 301; i <= 320; i++) {
					final int id = i;
					session.newEntity(() -> new Dept(id, "A" + id));
				}
			});
			final List<Integer> visited = new ArrayList<>();
			borrowed.execute(Dept.class, WriteOptions.defaults().batchSize(3), session -> {
				session.select(Dept.class, "SELECT * FROM JC_DEPT WHERE ID BETWEEN 301 AND 320 ORDER BY NAME", Map.of());
				session.select(Emp.class);
				while (session.next(Dept.class)) {
					final Dept dept = session.getEntity(Dept.class);
					visited.add(dept.id());
					assertTrue(visited.size() <= 20, "a root was returned again");
					while (session.next(Emp.class)) {
						// The new roots have no children.
					}
					if (visited.size() == 1) {
						assertEquals(List.of("Snapshot"), openCursorTypes(connection));
					}
					session.update(dept, new Dept(dept.id(), "B" + dept.id()));
				}
			});
			assertEquals(IntStream.rangeClosed(301, 320).boxed().toList(), visited);
			connection.rollback();
			connection.setAutoCommit(true);
		}
	}

	/** Types of the open cursors, without the one of this query. */
	private static List<String> openCursorTypes(final Connection connection) {
		final List<String> types = new ArrayList<>();
		try (Statement statement = connection.createStatement();
				ResultSet resultSet = statement
						.executeQuery("SELECT properties FROM sys.dm_exec_cursors(@@SPID) WHERE is_open = 1")) {
			while (resultSet.next()) {
				types.add(resultSet.getString(1).split("\\|")[1].trim());
			}
		} catch (final SQLException e) {
			throw new IllegalStateException(e);
		}
		return types;
	}

	@Test
	void mergeOnTheIdentityKey() throws SQLException {
		client.merge(new Emp(6100L, "M1", "inserted"));
		client.merge(new Emp(6100L, "M1", "updated"));
		assertEquals("updated", find("M1").name);
		assertEquals(6100L, find("M1").id);
		try (Connection connection = dataSource.getConnection()) {
			assertSettingIsOff(connection);
		}
	}

	@Test
	void borrowedConnectionNeedsTheDeclaration() throws SQLException {
		final Catalog catalog = (Catalog) SchemaDeclaration.builder().declare(Dept.class, Emp.class)
				.database("Microsoft SQL Server", 16, 0).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile()
				.candidate();
		try (Connection connection = dataSource.getConnection()) {
			connection.setAutoCommit(false);
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).schema(catalog)
					.register(Dept.class, Emp.class).build();
			assertThrows(WriteException.class, () -> borrowed.insert(new Emp(6200L, "W1", "a"), PRESERVE));
			borrowed.insert(new Emp(6200L, "W1", "a"), PRESERVE.identityInsertInitiallyOff());
			assertSettingIsOff(connection);
			connection.rollback();
			connection.setAutoCommit(true);
		}
		assertNull(find("W1"));
	}
}
