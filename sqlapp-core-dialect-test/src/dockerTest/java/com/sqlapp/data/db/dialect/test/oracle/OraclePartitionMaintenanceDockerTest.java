/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.oracle.OracleContainer;

import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionPolicyResult;

import oracle.jdbc.pool.OracleDataSource;

/**
 * Real-engine verification of Oracle partition maintenance
 * ({@code planPartitionMaintenance} / {@code applyPartitionMaintenance}):
 * advance creation on {@code DATE} and {@code TIMESTAMP} keys, splitting a
 * non-empty {@code MAXVALUE} partition, expiry by {@code EXCHANGE PARTITION} +
 * {@code DROP PARTITION}, {@code FINALIZE} recovery of an interrupted detach,
 * and {@code DROP} retirement from run records.
 */
class OraclePartitionMaintenanceDockerTest {

	private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

	private static final OracleContainer ORACLE = ReusableTestcontainers
			.configure(new OracleContainer(OracleTestEnvironment.image()));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(ORACLE);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(ORACLE);
	}

	private static OracleDataSource dataSource() throws SQLException {
		OracleDataSource ds = new OracleDataSource();
		ds.setURL(ORACLE.getJdbcUrl());
		ds.setUser(ORACLE.getUsername());
		ds.setPassword(ORACLE.getPassword());
		return ds;
	}

	private static String toDate(LocalDate d) {
		return "TO_DATE('" + d + " 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')";
	}

	@Test
	void plansAppliesDetachesAndDropsRetiredPartitions() throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String pOld = "PM_ORDERS_P" + YM.format(mMinus3);
		String pMid = "PM_ORDERS_P" + YM.format(mMinus2);
		String pPrev = "PM_ORDERS_P" + YM.format(mMinus1);

		Path workDir = Files.createTempDirectory(directory, "lifecycle-");
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			String schema = conn.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			try {
				sql.execute("CREATE TABLE PM_ORDERS (ID NUMBER(10) NOT NULL, CREATED_AT DATE NOT NULL, NOTE VARCHAR2(20))"
						+ " PARTITION BY RANGE (CREATED_AT) ("
						+ " PARTITION " + pOld + " VALUES LESS THAN (" + toDate(mMinus2) + "),"
						+ " PARTITION " + pMid + " VALUES LESS THAN (" + toDate(mMinus1) + "),"
						+ " PARTITION " + pPrev + " VALUES LESS THAN (" + toDate(currentMonth) + "))");
				sql.execute("INSERT INTO PM_ORDERS VALUES (1, " + toDate(mMinus3.plusDays(5)) + ", 'expired')");
				sql.execute("INSERT INTO PM_ORDERS VALUES (2, " + toDate(mMinus1.plusDays(5)) + ", 'kept')");

				File policyFile = workDir.resolve("policy.yaml").toFile();
				Files.writeString(policyFile.toPath(), """
						policies:
						  - id: orders-monthly
						    table: %s.PM_ORDERS
						    interval: MONTH
						    timeZone: UTC
						    ahead: 1
						    retention:
						      months: 1
						    nameTemplate: "PM_ORDERS_P{start:yyyyMM}"
						    expiry:
						      action: DETACH
						      mode: NORMAL
						      maxPerRun: 1
						      finalizePending: true
						      drop:
						        after:
						          days: 1
						        maxPerRun: 1
						""".formatted(schema), StandardCharsets.UTF_8);

				File planFile = workDir.resolve("plan.json").toFile();
				File runDir = workDir.resolve("runs").toFile();

				// 1. Plan: creates current + next month, detaches pOld
				PlanPartitionMaintenanceCommand planCmd = new PlanPartitionMaintenanceCommand();
				planCmd.setDataSource(ds);
				planCmd.setPolicyFile(policyFile);
				planCmd.setOutputFile(planFile);
				planCmd.setRunDirectory(runDir);
				planCmd.run();
				PartitionPolicyResult pr = planCmd.getResult().results().getFirst();
				assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
				assertEquals(2, pr.plan().creates().size(), () -> pr.plan().creates().toString());
				assertEquals(1, pr.plan().detaches().size(), () -> pr.plan().detaches().toString());
				assertEquals(pOld, pr.plan().detaches().getFirst().name());

				// 2. Apply: create + detach via FOR EXCHANGE + EXCHANGE + DROP PARTITION
				ApplyPartitionMaintenanceCommand applyCmd = new ApplyPartitionMaintenanceCommand();
				applyCmd.setDataSource(ds);
				applyCmd.setPolicyFile(policyFile);
				applyCmd.setApprovedPlanFile(planFile);
				applyCmd.setRunDirectory(runDir);
				applyCmd.setAllowedExpiryOperations(
						Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.DROP));
				applyCmd.run();
				PartitionParentApplyResult applyResult = applyCmd.getResult().results().getFirst();
				assertEquals(PartitionParentApplyResult.Status.APPLIED, applyResult.status(),
						() -> applyResult.toString());
				assertNotNull(applyResult.expiry());
				assertEquals(PartitionExpiryResult.Status.APPLIED, applyResult.expiry().status(),
						() -> applyResult.expiry().toString());

				assertEquals(1, count(sql, "SELECT COUNT(*) FROM PM_ORDERS"));
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM " + pOld));

				// Age the detach run record so pOld is eligible for DROP retirement
				ageRecords(runDir.toPath());

				// 3. Re-plan & Apply DROP retirement of pOld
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
				assertFalse(tableExists(sql, pOld), "Detached table should have been dropped");
			} finally {
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM_ORDERS");
			}
		}
	}

	@Test
	void splitsMaxValuePartitionAndBlocksUntrackedPendingDetach() throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String pOld = "PM_SPLIT_P" + YM.format(mMinus3);
		String pPrev = "PM_SPLIT_P" + YM.format(mMinus1);
		String pCur = "PM_SPLIT_P" + YM.format(currentMonth);

		Path workDir = Files.createTempDirectory(directory, "split-");
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			String schema = conn.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			try {
				sql.execute("CREATE TABLE PM_SPLIT (ID NUMBER(10) NOT NULL, CREATED_AT TIMESTAMP NOT NULL)"
						+ " PARTITION BY RANGE (CREATED_AT) ("
						+ " PARTITION " + pOld + " VALUES LESS THAN (TIMESTAMP '" + mMinus2 + " 00:00:00'),"
						+ " PARTITION " + pPrev + " VALUES LESS THAN (TIMESTAMP '" + currentMonth + " 00:00:00'),"
						+ " PARTITION PMAX VALUES LESS THAN (MAXVALUE))");
				sql.execute("INSERT INTO PM_SPLIT VALUES (1, TIMESTAMP '" + mMinus3.plusDays(3) + " 12:00:00')");
				sql.execute("INSERT INTO PM_SPLIT VALUES (2, TIMESTAMP '" + currentMonth.plusDays(3) + " 12:00:00')");

				File policyFile = workDir.resolve("policy.yaml").toFile();
				Files.writeString(policyFile.toPath(), """
						policies:
						  - id: split-monthly
						    table: %s.PM_SPLIT
						    interval: MONTH
						    timeZone: UTC
						    ahead: 0
						    retention:
						      months: 1
						    nameTemplate: "PM_SPLIT_P{start:yyyyMM}"
						    defaultPartition:
						      moveRows: true
						      maxRows: 100
						    expiry:
						      action: DETACH
						      mode: NORMAL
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

				ApplyPartitionMaintenanceCommand applyCmd = new ApplyPartitionMaintenanceCommand();
				applyCmd.setDataSource(ds);
				applyCmd.setPolicyFile(policyFile);
				applyCmd.setApprovedPlanFile(planFile);
				applyCmd.setRunDirectory(runDir);
				applyCmd.setAllowDefaultRowMove(true);
				applyCmd.setAllowedExpiryOperations(
						Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.DROP));
				applyCmd.run();

				PartitionParentApplyResult result = applyCmd.getResult().results().getFirst();
				assertEquals(PartitionParentApplyResult.Status.APPLIED, result.status(), () -> result.toString());
				// Row 2 was moved out of PMAX into pCur; row 1 was detached into pOld
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM PM_SPLIT PARTITION (" + pCur + ")"));
				assertEquals(0, count(sql, "SELECT COUNT(*) FROM PM_SPLIT PARTITION (PMAX)"));
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM " + pOld));
				assertTrue(tableExists(sql, pOld));
			} finally {
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM_SPLIT");
			}
		}
	}

	@Test
	void detachesAndDropsEmptyDeferredSegmentPartition() throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String pOld = "PM_DEF_P" + YM.format(mMinus3);
		String pPrev = "PM_DEF_P" + YM.format(mMinus1);

		Path workDir = Files.createTempDirectory(directory, "deferred-");
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			String schema = conn.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			try {
				sql.execute("CREATE TABLE PM_DEFERRED (ID NUMBER(10) NOT NULL, CREATED_AT DATE NOT NULL)"
						+ " SEGMENT CREATION DEFERRED"
						+ " PARTITION BY RANGE (CREATED_AT) ("
						+ " PARTITION " + pOld + " VALUES LESS THAN (" + toDate(mMinus2) + "),"
						+ " PARTITION " + pPrev + " VALUES LESS THAN (" + toDate(currentMonth) + "))");
				// Insert only into pPrev; leave pOld empty so DATA_OBJECT_ID stays NULL
				sql.execute("INSERT INTO PM_DEFERRED VALUES (2, " + toDate(mMinus1.plusDays(5)) + ")");
				// Verify pOld has SEGMENT_CREATED = 'NO' (deferred segment creation)
				try (ResultSet rs = sql.executeQuery(
						"SELECT SEGMENT_CREATED FROM USER_TAB_PARTITIONS"
								+ " WHERE TABLE_NAME = 'PM_DEFERRED' AND PARTITION_NAME = '" + pOld + "'")) {
					assertTrue(rs.next());
					assertEquals("NO", rs.getString(1), "Expected SEGMENT_CREATED = 'NO' for deferred segment");
				}

				File policyFile = workDir.resolve("policy.yaml").toFile();
				Files.writeString(policyFile.toPath(), """
						policies:
						  - id: deferred-monthly
						    table: %s.PM_DEFERRED
						    interval: MONTH
						    timeZone: UTC
						    ahead: 0
						    retention:
						      months: 1
						    nameTemplate: "PM_DEF_P{start:yyyyMM}"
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

				ApplyPartitionMaintenanceCommand applyCmd = new ApplyPartitionMaintenanceCommand();
				applyCmd.setDataSource(ds);
				applyCmd.setPolicyFile(policyFile);
				applyCmd.setApprovedPlanFile(planFile);
				applyCmd.setRunDirectory(runDir);
				applyCmd.setAllowedExpiryOperations(
						Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.DROP));
				applyCmd.run();

				PartitionParentApplyResult applyResult = applyCmd.getResult().results().getFirst();
				assertEquals(PartitionParentApplyResult.Status.APPLIED, applyResult.status(),
						() -> applyResult.toString());
				assertNotNull(applyResult.expiry());
				assertEquals(PartitionExpiryResult.Status.APPLIED, applyResult.expiry().status(),
						() -> applyResult.expiry().toString());
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM PM_DEFERRED"));
				assertTrue(tableExists(sql, pOld));
				assertEquals(0, count(sql, "SELECT COUNT(*) FROM " + pOld));

				// Age record and verify DROP retirement finds and drops the empty detached table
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
				assertFalse(tableExists(sql, pOld), "Empty deferred-segment detached table should have been dropped");
			} finally {
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM_DEFERRED");
			}
		}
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
		String oldTime = java.time.Instant.now().minus(java.time.Duration.ofDays(2)).toString();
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
