/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.oracle.OracleContainer;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Real-engine verification of Oracle schema-diff partition membership mapping
 * ({@code ATTACH_PARTITION} / {@code DETACH_PARTITION} via
 * {@code EXCHANGE PARTITION}).
 */
class OraclePartitionAttachDetachTest {

	private static final OracleContainer ORACLE = ReusableTestcontainers
			.configure(new OracleContainer(OracleTestEnvironment.image()));

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(ORACLE);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(ORACLE);
	}

	@Test
	void attachesAndDetachesHeapPartitionViaExchangePartition() throws Exception {
		try (Connection connection = ORACLE.createConnection(""); Statement sql = connection.createStatement()) {
			String schemaName = connection.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			OracleTestEnvironment.assertExpectedDialect(dialect);
			try {
				sql.execute("CREATE TABLE EX_EVENTS (ID NUMBER(10) NOT NULL, NOTE VARCHAR2(20))"
						+ " PARTITION BY RANGE (ID) (PARTITION EX_P1 VALUES LESS THAN (100))");
				sql.execute("CREATE INDEX EX_EVENTS_LOCAL_IX ON EX_EVENTS (NOTE) LOCAL");
				sql.execute("CREATE INDEX EX_EVENTS_GLOBAL_IX ON EX_EVENTS (ID)");
				sql.execute("INSERT INTO EX_EVENTS VALUES (1, 'jan')");
				sql.execute("CREATE TABLE EX_P2 FOR EXCHANGE WITH TABLE EX_EVENTS");
				sql.execute("INSERT INTO EX_P2 VALUES (150, 'feb')");

				// 1. ATTACH: ADD PARTITION EX_P2 + EXCHANGE PARTITION EX_P2 WITH TABLE EX_P2
				Schema beforeAttach = readSchema(connection, dialect, schemaName, List.of("EX_EVENTS", "EX_P2"));
				Schema afterAttach = beforeAttach.clone();
				afterAttach.getTables().get("EX_EVENTS").getPartitioning().getPartitions()
						.add(new Partition("EX_P2").setHighValue("200"));
				Partition localIdxPart = new Partition("EX_P2").setHighValue("200");
				localIdxPart.getSpecifics().put("oracle.index.status", "USABLE");
				afterAttach.getTables().get("EX_EVENTS").getIndexes().get("EX_EVENTS_LOCAL_IX").getPartitioning()
						.getPartitions().add(localIdxPart);
				afterAttach.getTables().get("EX_P2")
						.setPartitionParent(new Table("EX_EVENTS").setSchemaName(schemaName), null, "200");

				List<SqlOperation> attachOps = diffSql(dialect, beforeAttach, afterAttach, true, false);
				assertEquals(3, attachOps.size(), () -> attachOps.toString());
				assertTrue(attachOps.get(0).getSqlText().contains("ADD PARTITION EX_P2"),
						() -> attachOps.toString());
				assertEquals(SqlType.ATTACH_PARTITION, attachOps.get(1).getSqlType(), () -> attachOps.toString());
				assertTrue(attachOps.get(1).getSqlText().contains("EXCHANGE PARTITION EX_P2 WITH TABLE"),
						() -> attachOps.toString());
				assertEquals(SqlType.REBUILD, attachOps.get(2).getSqlType(), () -> attachOps.toString());
				assertTrue(attachOps.get(2).getSqlText().contains("REBUILD PARTITION EX_P2"),
						() -> attachOps.toString());
				for (SqlOperation op : attachOps) {
					sql.execute(op.getSqlText());
				}
				assertEquals(List.of(1, 150), ids(sql, "EX_EVENTS"));
				assertEquals(List.of(), ids(sql, "EX_P2"));
				assertIndexesValid(sql, "EX_EVENTS");

				// 2. DETACH: EXCHANGE PARTITION EX_P2 WITH TABLE EX_P2 + DROP PARTITION EX_P2
				Schema beforeDetach = readSchema(connection, dialect, schemaName, List.of("EX_EVENTS", "EX_P2"));
				beforeDetach.getTables().get("EX_P2")
						.setPartitionParent(new Table("EX_EVENTS").setSchemaName(schemaName), null, "200");
				Schema afterDetach = beforeDetach.clone();
				afterDetach.getTables().get("EX_P2").setPartitionParent(null);
				afterDetach.getTables().get("EX_EVENTS").getPartitioning().getPartitions().remove("EX_P2");
				afterDetach.getTables().get("EX_EVENTS").getIndexes().get("EX_EVENTS_LOCAL_IX").getPartitioning()
						.getPartitions().remove("EX_P2");

				List<SqlOperation> detachOps = diffSql(dialect, beforeDetach, afterDetach, false, true);
				assertEquals(SqlType.DETACH_PARTITION, detachOps.getFirst().getSqlType(), () -> detachOps.toString());
				assertTrue(detachOps.getFirst().getSqlText().contains("EXCHANGE PARTITION EX_P2 WITH TABLE"),
						() -> detachOps.toString());
				assertTrue(detachOps.stream().anyMatch(o -> o.getSqlText().contains("DROP PARTITION EX_P2")),
						() -> detachOps.toString());
				for (SqlOperation op : detachOps) {
					sql.execute(op.getSqlText());
				}
				assertEquals(List.of(1), ids(sql, "EX_EVENTS"));
				assertEquals(List.of(150), ids(sql, "EX_P2"));
				assertIndexesValid(sql, "EX_EVENTS");
			} finally {
				dropQuietly(sql, "EX_P2");
				dropQuietly(sql, "EX_EVENTS");
			}
		}
	}

	@Test
	void attachWithValidationRejectsOutOfBoundRows() throws Exception {
		try (Connection connection = ORACLE.createConnection(""); Statement sql = connection.createStatement()) {
			String schemaName = connection.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			try {
				sql.execute("CREATE TABLE EX_OOB (ID NUMBER(10) NOT NULL, NOTE VARCHAR2(20))"
						+ " PARTITION BY RANGE (ID) (PARTITION EX_OOB_P1 VALUES LESS THAN (100))");
				sql.execute("CREATE TABLE EX_OOB_P2 FOR EXCHANGE WITH TABLE EX_OOB");
				// Row 999 violates VALUES LESS THAN (200)
				sql.execute("INSERT INTO EX_OOB_P2 VALUES (999, 'oob')");

				Schema before = readSchema(connection, dialect, schemaName, List.of("EX_OOB", "EX_OOB_P2"));
				Schema after = before.clone();
				after.getTables().get("EX_OOB").getPartitioning().getPartitions()
						.add(new Partition("EX_OOB_P2").setHighValue("200"));
				after.getTables().get("EX_OOB_P2")
						.setPartitionParent(new Table("EX_OOB").setSchemaName(schemaName), null, "200");

				List<SqlOperation> ops = diffSql(dialect, before, after, true, false);
				assertEquals(2, ops.size(), () -> ops.toString());
				sql.execute(ops.get(0).getSqlText());
				SQLException ex = assertThrows(SQLException.class, () -> sql.execute(ops.get(1).getSqlText()));
				assertTrue(ex.getErrorCode() == 14099 || ex.getMessage().contains("ORA-14099"), ex.getMessage());
			} finally {
				dropQuietly(sql, "EX_OOB_P2");
				dropQuietly(sql, "EX_OOB");
			}
		}
	}

	@Test
	void detachesIotPartitionWithUpdateGlobalIndexes() throws Exception {
		try (Connection connection = ORACLE.createConnection(""); Statement sql = connection.createStatement()) {
			String schemaName = connection.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			try {
				sql.execute("CREATE TABLE EX_IOT (ID NUMBER(10) NOT NULL, NOTE VARCHAR2(20), PRIMARY KEY (ID))"
						+ " ORGANIZATION INDEX PARTITION BY RANGE (ID)"
						+ " (PARTITION EX_IOT_P1 VALUES LESS THAN (100), PARTITION EX_IOT_P2 VALUES LESS THAN (200))");
				sql.execute("INSERT INTO EX_IOT VALUES (1, 'jan')");
				sql.execute("INSERT INTO EX_IOT VALUES (150, 'feb')");
				sql.execute("CREATE TABLE EX_IOT_P2 FOR EXCHANGE WITH TABLE EX_IOT");

				Schema before = readSchema(connection, dialect, schemaName, List.of("EX_IOT", "EX_IOT_P2"));
				before.getTables().get("EX_IOT_P2")
						.setPartitionParent(new Table("EX_IOT").setSchemaName(schemaName), null, "200");
				Schema after = before.clone();
				after.getTables().get("EX_IOT_P2").setPartitionParent(null);
				after.getTables().get("EX_IOT").getPartitioning().getPartitions().remove("EX_IOT_P2");

				List<SqlOperation> ops = diffSql(dialect, before, after, false, true);
				assertEquals(2, ops.size(), () -> ops.toString());
				assertEquals(SqlType.DETACH_PARTITION, ops.get(0).getSqlType());
				assertTrue(ops.get(0).getSqlText().contains("UPDATE GLOBAL INDEXES"), ops.get(0).getSqlText());
				for (SqlOperation op : ops) {
					sql.execute(op.getSqlText());
				}
				assertEquals(List.of(1), ids(sql, "EX_IOT"));
				assertEquals(List.of(150), ids(sql, "EX_IOT_P2"));
			} finally {
				dropQuietly(sql, "EX_IOT_P2");
				dropQuietly(sql, "EX_IOT");
			}
		}
	}

	private static Schema readSchema(Connection connection, Dialect dialect, String schemaName, List<String> tables)
			throws Exception {
		Schema schema = new Schema(schemaName);
		schema.setDialect(dialect);
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName(schemaName);
		for (String name : tables) {
			reader.setObjectName(name);
			Table table = reader.getAllFull(connection).getFirst();
			schema.getTables().add(table);
		}
		return schema;
	}

	private static List<SqlOperation> diffSql(Dialect dialect, Schema before, Schema after, boolean allowAdd,
			boolean allowDrop) {
		SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		registry.getTableOptions().setAllowAddPartition(allowAdd);
		registry.getTableOptions().setAllowDropPartition(allowDrop);
		return registry
				.createSql(before.diff(after, new DefaultSchemaEqualsHandler().setComparePartitions(true)));
	}

	private static List<Integer> ids(Statement sql, String table) throws SQLException {
		List<Integer> result = new ArrayList<>();
		try (ResultSet rs = sql.executeQuery("SELECT ID FROM " + table + " ORDER BY ID")) {
			while (rs.next()) {
				result.add(rs.getInt(1));
			}
		}
		return result;
	}

	private static void assertIndexesValid(Statement sql, String table) throws SQLException {
		try (ResultSet rs = sql.executeQuery(
				"SELECT COUNT(*) FROM USER_INDEXES WHERE TABLE_NAME = '" + table + "' AND STATUS NOT IN ('VALID', 'N/A')")) {
			assertTrue(rs.next());
			assertEquals(0, rs.getInt(1));
		}
		try (ResultSet rs = sql.executeQuery(
				"SELECT COUNT(*) FROM USER_IND_PARTITIONS P JOIN USER_INDEXES I ON I.INDEX_NAME = P.INDEX_NAME"
						+ " WHERE I.TABLE_NAME = '" + table + "' AND P.STATUS <> 'USABLE'")) {
			assertTrue(rs.next());
			assertEquals(0, rs.getInt(1));
		}
	}

	private static void dropQuietly(Statement sql, String table) {
		try {
			sql.execute("DROP TABLE " + table + " PURGE");
		} catch (SQLException ignored) {
		}
	}
}
