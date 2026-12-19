/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.oracle.Oracle18c;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

import oracle.jdbc.pool.OracleDataSource;

/**
 * Real-engine verification on Oracle 18c Express Edition
 * ({@code gvenzl/oracle-xe:18-slim-faststart}): partition maintenance
 * ({@code planPartitionMaintenance} / {@code applyPartitionMaintenance}) and
 * schema-diff {@code EXCHANGE PARTITION} mapping.
 */
class Oracle18cPartitionMaintenanceDockerTest {

	private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

	@SuppressWarnings("resource")
	private static final GenericContainer<?> ORACLE_18C = new GenericContainer<>("gvenzl/oracle-xe:18-slim-faststart")
			.withExposedPorts(1521)
			.withEnv("ORACLE_PASSWORD", "testpass")
			.withEnv("APP_USER", "test")
			.withEnv("APP_USER_PASSWORD", "test")
			.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
					.withStartupTimeout(Duration.ofMinutes(5)));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ORACLE_18C.start();
	}

	@AfterAll
	static void stop() {
		ORACLE_18C.stop();
	}

	private static OracleDataSource dataSource() throws SQLException {
		OracleDataSource ds = new OracleDataSource();
		ds.setURL("jdbc:oracle:thin:@//" + ORACLE_18C.getHost() + ":" + ORACLE_18C.getMappedPort(1521) + "/XEPDB1");
		ds.setUser("test");
		ds.setPassword("test");
		return ds;
	}

	private static String toDate(LocalDate d) {
		return "TO_DATE('" + d + " 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')";
	}

	@Test
	void verifiesPartitionMaintenanceAndSchemaDiffExchangeOnOracle18c() throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String pOld = "PM18_P" + YM.format(mMinus3);
		String pPrev = "PM18_P" + YM.format(mMinus1);
		String pCur = "PM18_P" + YM.format(currentMonth);

		Path workDir = Files.createTempDirectory(directory, "ora18-");
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			assertInstanceOf(Oracle18c.class, dialect, "Expected Oracle18c dialect, got " + dialect);
			assertEquals(18, conn.getMetaData().getDatabaseMajorVersion());
			String schema = conn.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			try {
				// Part 1: Partition maintenance (SPLIT MAXVALUE + DETACH + DROP retirement)
				sql.execute("CREATE TABLE PM18_ORDERS (ID NUMBER(10) NOT NULL, CREATED_AT DATE NOT NULL)"
						+ " PARTITION BY RANGE (CREATED_AT) ("
						+ " PARTITION " + pOld + " VALUES LESS THAN (" + toDate(mMinus2) + "),"
						+ " PARTITION " + pPrev + " VALUES LESS THAN (" + toDate(currentMonth) + "),"
						+ " PARTITION PMAX VALUES LESS THAN (MAXVALUE))");
				sql.execute("INSERT INTO PM18_ORDERS VALUES (1, " + toDate(mMinus3.plusDays(5)) + ")");
				sql.execute("INSERT INTO PM18_ORDERS VALUES (2, " + toDate(currentMonth.plusDays(5)) + ")");

				File policyFile = workDir.resolve("policy.yaml").toFile();
				Files.writeString(policyFile.toPath(), """
						policies:
						  - id: orders-18c
						    table: %s.PM18_ORDERS
						    interval: MONTH
						    timeZone: UTC
						    ahead: 0
						    retention:
						      months: 1
						    nameTemplate: "PM18_P{start:yyyyMM}"
						    defaultPartition:
						      moveRows: true
						      maxRows: 100
						    expiry:
						      action: DETACH
						      mode: NORMAL
						      maxPerRun: 1
						      drop:
						        after:
						          days: 1
						        maxPerRun: 1
						""".formatted(schema), StandardCharsets.UTF_8);

				File planFile = workDir.resolve("plan.json").toFile();
				File runDir = workDir.resolve("runs").toFile();

				PlanPartitionMaintenanceCommand planCmd = new PlanPartitionMaintenanceCommand();
				planCmd.setDataSource(ds);
				planCmd.setPolicyFile(policyFile);
				planCmd.setOutputFile(planFile);
				planCmd.setRunDirectory(runDir);
				planCmd.run();
				PartitionPolicyResult pr = planCmd.getResult().results().getFirst();
				assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());

				ApplyPartitionMaintenanceCommand applyCmd = new ApplyPartitionMaintenanceCommand();
				applyCmd.setDataSource(ds);
				applyCmd.setPolicyFile(policyFile);
				applyCmd.setApprovedPlanFile(planFile);
				applyCmd.setRunDirectory(runDir);
				applyCmd.setAllowDefaultRowMove(true);
				applyCmd.setAllowedExpiryOperations(
						Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.DROP));
				applyCmd.run();

				PartitionParentApplyResult applyResult = applyCmd.getResult().results().getFirst();
				assertEquals(PartitionParentApplyResult.Status.APPLIED, applyResult.status(),
						() -> applyResult.toString());
				assertNotNull(applyResult.expiry());
				assertEquals(PartitionExpiryResult.Status.APPLIED, applyResult.expiry().status(),
						() -> applyResult.expiry().toString());
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM PM18_ORDERS PARTITION (" + pCur + ")"));
				assertEquals(0, count(sql, "SELECT COUNT(*) FROM PM18_ORDERS PARTITION (PMAX)"));
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM " + pOld));

				// Age detach record and run DROP retirement
				ageRecords(runDir.toPath());
				File planFile2 = workDir.resolve("plan2.json").toFile();
				PlanPartitionMaintenanceCommand planCmd2 = new PlanPartitionMaintenanceCommand();
				planCmd2.setDataSource(ds);
				planCmd2.setPolicyFile(policyFile);
				planCmd2.setOutputFile(planFile2);
				planCmd2.setRunDirectory(runDir);
				planCmd2.run();

				ApplyPartitionMaintenanceCommand dropCmd = new ApplyPartitionMaintenanceCommand();
				dropCmd.setDataSource(ds);
				dropCmd.setPolicyFile(policyFile);
				dropCmd.setApprovedPlanFile(planFile2);
				dropCmd.setRunDirectory(runDir);
				dropCmd.setAllowedExpiryOperations(
						Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.DROP));
				dropCmd.run();
				assertFalse(tableExists(sql, pOld));

				// Part 2: Schema diff ATTACH via EXCHANGE PARTITION + local index REBUILD
				sql.execute("CREATE TABLE EX18_EVENTS (ID NUMBER(10) NOT NULL, NOTE VARCHAR2(20))"
						+ " PARTITION BY RANGE (ID) (PARTITION EX18_P1 VALUES LESS THAN (100))");
				sql.execute("CREATE INDEX EX18_LOCAL_IX ON EX18_EVENTS (NOTE) LOCAL");
				sql.execute("INSERT INTO EX18_EVENTS VALUES (1, 'jan')");
				sql.execute("CREATE TABLE EX18_P2 FOR EXCHANGE WITH TABLE EX18_EVENTS");
				sql.execute("INSERT INTO EX18_P2 VALUES (150, 'feb')");

				Schema before = readSchema(conn, dialect, schema, List.of("EX18_EVENTS", "EX18_P2"));
				Schema after = before.clone();
				after.getTables().get("EX18_EVENTS").getPartitioning().getPartitions()
						.add(new Partition("EX18_P2").setHighValue("200"));
				Partition localSeg = new Partition("EX18_P2").setHighValue("200");
				localSeg.getSpecifics().put("oracle.index.status", "USABLE");
				after.getTables().get("EX18_EVENTS").getIndexes().get("EX18_LOCAL_IX").getPartitioning()
						.getPartitions().add(localSeg);
				after.getTables().get("EX18_P2")
						.setPartitionParent(new Table("EX18_EVENTS").setSchemaName(schema), null, "200");

				SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				registry.getTableOptions().setAllowAddPartition(true);
				List<SqlOperation> ops = registry.createSql(
						before.diff(after, new DefaultSchemaEqualsHandler().setComparePartitions(true)));
				assertEquals(3, ops.size(), () -> ops.toString());
				assertEquals(SqlType.ATTACH_PARTITION, ops.get(1).getSqlType());
				assertEquals(SqlType.REBUILD, ops.get(2).getSqlType());
				for (SqlOperation op : ops) {
					sql.execute(op.getSqlText());
				}
				assertEquals(List.of(1, 150), ids(sql, "EX18_EVENTS"));
				assertEquals(0, count(sql,
						"SELECT COUNT(*) FROM USER_IND_PARTITIONS P JOIN USER_INDEXES I ON I.INDEX_NAME = P.INDEX_NAME"
								+ " WHERE I.TABLE_NAME = 'EX18_EVENTS' AND P.STATUS <> 'USABLE'"));
			} finally {
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM18_ORDERS");
				dropQuietly(sql, "EX18_P2");
				dropQuietly(sql, "EX18_EVENTS");
			}
		}
	}

	private static Schema readSchema(Connection conn, Dialect dialect, String schemaName, List<String> tables)
			throws Exception {
		Schema schema = new Schema(schemaName);
		schema.setDialect(dialect);
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName(schemaName);
		for (String name : tables) {
			reader.setObjectName(name);
			schema.getTables().add(reader.getAllFull(conn).getFirst());
		}
		return schema;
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

	private static long count(Statement sql, String query) throws SQLException {
		try (ResultSet rs = sql.executeQuery(query)) {
			assertTrue(rs.next());
			return rs.getLong(1);
		}
	}

	private static boolean tableExists(Statement sql, String tableName) throws SQLException {
		try (ResultSet rs = sql.executeQuery(
				"SELECT COUNT(*) FROM USER_TABLES WHERE TABLE_NAME = '" + tableName.toUpperCase(Locale.ROOT) + "'")) {
			assertTrue(rs.next());
			return rs.getInt(1) > 0;
		}
	}

	private static void ageRecords(Path runDir) throws Exception {
		String oldTime = java.time.Instant.now().minus(Duration.ofDays(2)).toString();
		try (var stream = Files.walk(runDir)) {
			for (Path file : stream.filter(p -> p.toString().endsWith(".json")).toList()) {
				String text = Files.readString(file, StandardCharsets.UTF_8);
				String aged = text.replaceAll("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z", oldTime);
				Files.writeString(file, aged, StandardCharsets.UTF_8);
			}
		}
	}

	private static void dropQuietly(Statement sql, String table) {
		try {
			sql.execute("DROP TABLE " + table + " PURGE");
		} catch (SQLException ignored) {
		}
	}
}
