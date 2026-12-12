/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test.firebird;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.firebird.Firebird30;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.jdbc.sql.ParameterDirection;

/** Firebird 3 compatibility coverage for the metadata reader tree. */
class Firebird30MetadataReaderTest {
	private static final String PASSWORD = "masterkey";
	private static final GenericContainer<?> FIREBIRD = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse("jacobalberty/firebird:v3.0"))
					.withEnv("ISC_PASSWORD", PASSWORD).withEnv("FIREBIRD_DATABASE", "test.fdb").withExposedPorts(3050)
					.waitingFor(Wait.forListeningPort()));

	@BeforeAll
	static void startContainer() {
		ReusableTestcontainers.start(FIREBIRD);
	}

	@AfterAll
	static void stopContainer() {
		ReusableTestcontainers.stop(FIREBIRD);
	}

	@Test
	void recreatesSequenceStartAndIncrement() throws SQLException {
		try (Connection connection = createConnection(); Statement statement = connection.createStatement()) {
			try {
				statement.execute("CREATE SEQUENCE AUDIT_SEQUENCE START WITH 50 INCREMENT BY 5");
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = dialect.getCatalogReader().getSchemaReader().getSequenceReader();
				reader.setObjectName("AUDIT_SEQUENCE");
				var original = reader.getAll(connection).get(0);
				assertEquals(50, original.getStartValue().intValue());
				assertEquals(5, original.getIncrementBy().intValue());
				statement.execute("DROP SEQUENCE AUDIT_SEQUENCE");
				for (var sql : dialect.createSqlFactoryRegistry().createSql(original,
						com.sqlapp.data.db.sql.SqlType.CREATE)) {
					statement.execute(sql.getSqlText());
				}
				var recreated = reader.getAll(connection).get(0);
				assertEquals(original.getStartValue(), recreated.getStartValue());
				assertEquals(original.getIncrementBy(), recreated.getIncrementBy());
				try (var rs = statement.executeQuery("SELECT NEXT VALUE FOR AUDIT_SEQUENCE FROM RDB$DATABASE")) {
					rs.next();
					assertEquals(55, rs.getLong(1)); // Firebird 3 uses START WITH as the current value.
				}
			} finally {
				statement.execute("DROP SEQUENCE AUDIT_SEQUENCE");
			}
		}
	}

	@Test
	void readsCoreSchemaObjectsWithThe30Reader() throws SQLException {
		try (Connection connection = createConnection(); Statement statement = connection.createStatement()) {
			createObjects(statement);
			assertInstanceOf(Firebird30.class, DialectResolver.getInstance().getDialect(connection));
			var schema = SchemaUtils.getSchema(connection, null, "METADATA30_PARENT", "METADATA30_CHILD",
					"METADATA30_VIEW", "METADATA30_PROCEDURE", "METADATA30_FUNCTION").orElseThrow();

			var parent = schema.getTables().get("METADATA30_PARENT");
			assertNotNull(parent);
			assertTrue(parent.getColumns().get("ID").isIdentity());
			var primaryKey = assertInstanceOf(UniqueConstraint.class,
					parent.getConstraints().getPrimaryKeyConstraint());
			assertEquals("ID", primaryKey.getColumns().get(0).getName());

			var child = schema.getTables().get("METADATA30_CHILD");
			var foreignKey = child.getConstraints().stream().filter(ForeignKeyConstraint.class::isInstance)
					.map(ForeignKeyConstraint.class::cast).findFirst().orElseThrow();
			assertEquals("PARENT_ID", foreignKey.getColumns().get(0).getName());
			assertEquals("ID", foreignKey.getRelatedColumns().get(0).getName());
			assertEquals("CODE", child.getIndexes().get("IDX_METADATA30_CODE").getColumns().get(0).getName());

			var view = schema.getViews().get("METADATA30_VIEW");
			assertNotNull(view);
			assertTrue(String.join("\n", view.getStatement()).toUpperCase().contains("METADATA30_PARENT"));
			assertEquals(2, view.getColumns().size());

			var procedure = schema.getProcedures().get("METADATA30_PROCEDURE");
			assertNotNull(procedure);
			assertEquals(ParameterDirection.Input, procedure.getArguments().get("P_ID").getDirection());
			assertTrue(String.join("\n", procedure.getStatement()).toUpperCase().contains("P_VALUE = P_ID + 1"));

			var function = schema.getFunctions().get("METADATA30_FUNCTION");
			assertNotNull(function);
			assertEquals(DataType.INT, function.getArguments().get("P_VALUE").getDataType());
			assertEquals(DataType.INT, function.getReturning().getDataType());
			assertTrue(String.join("\n", function.getStatement()).toUpperCase().contains("RETURN P_VALUE + 1"));
		}
	}

	@Test
	void upsertMergeWorksOn30() throws Exception {
		try (Connection connection = createConnection()) {
			FirebirdBulkInsertTest.assertUpsertKeepsColumnsOutsideUpdateColumns(connection,
					"SQLAPP_UPSERT_COLUMNS_FB30");
		}
	}

	/**
	 * MON$TABLE_STATS has a row per statistics group; after DML in this attachment
	 * the table is still read exactly once.
	 */
	@Test
	void readsEachTableOnceDespiteMonitoringStatistics() throws SQLException {
		try (Connection connection = createConnection(); Statement statement = connection.createStatement()) {
			try {
				statement.execute("DROP TABLE METADATA30_STATS");
			} catch (SQLException ignored) {
			}
			statement.execute("CREATE TABLE METADATA30_STATS (ID INTEGER PRIMARY KEY, TXT VARCHAR(20))");
			connection.setAutoCommit(false);
			statement.execute("INSERT INTO METADATA30_STATS VALUES (1, 'a')");
			statement.execute("UPDATE METADATA30_STATS SET TXT = 'b' WHERE ID = 1");
			try (var rs = statement.executeQuery("SELECT COUNT(*) FROM METADATA30_STATS")) {
				rs.next();
			}
			try (var rs = statement
					.executeQuery("SELECT COUNT(*) FROM MON$TABLE_STATS WHERE MON$TABLE_NAME = 'METADATA30_STATS'")) {
				rs.next();
				// Precondition: statistics exist in more than one group.
				assertTrue(rs.getInt(1) > 1, "statistics rows: " + rs.getInt(1));
			}
			var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getSchemaReader()
					.getTableReader();
			reader.setObjectName("METADATA30_STATS");
			var tables = reader.getAll(connection);
			assertEquals(1, tables.size());
			// Diagnostic only: whether the database-wide group carries per-table counters.
			System.out.println("METADATA30_STATS statistics: " + tables.get(0).getStatistics());
			connection.commit();
		}
	}

	private Connection createConnection() throws SQLException {
		String url = "jdbc:firebirdsql://localhost:" + FIREBIRD.getMappedPort(3050)
				+ "//firebird/data/test.fdb?encoding=UTF8";
		return DriverManager.getConnection(url, "SYSDBA", PASSWORD);
	}

	private void createObjects(final Statement statement) throws SQLException {
		statement.execute("CREATE TABLE metadata30_parent ("
				+ "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, code VARCHAR(40))");
		statement.execute("CREATE TABLE metadata30_child (id BIGINT PRIMARY KEY, "
				+ "parent_id BIGINT NOT NULL, code VARCHAR(40), "
				+ "CONSTRAINT fk_metadata30_parent FOREIGN KEY (parent_id) " + "REFERENCES metadata30_parent(id))");
		statement.execute("CREATE INDEX idx_metadata30_code ON metadata30_child(code)");
		statement.execute("CREATE VIEW metadata30_view AS " + "SELECT id, code FROM metadata30_parent");
		statement.execute("CREATE PROCEDURE metadata30_procedure(p_id INTEGER) "
				+ "RETURNS (p_value INTEGER) AS BEGIN p_value = p_id + 1; SUSPEND; END");
		statement.execute("CREATE FUNCTION metadata30_function(p_value INTEGER) "
				+ "RETURNS INTEGER AS BEGIN RETURN p_value + 1; END");
	}
}
