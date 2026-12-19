/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.sqlserver;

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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import com.sqlapp.data.db.command.partition.ApplyPartitionMaintenanceCommand;
import com.sqlapp.data.db.command.partition.PlanPartitionMaintenanceCommand;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionPlanIssue;
import com.sqlapp.data.db.partition.PartitionPolicyResult;

/**
 * Real-engine verification of SQL Server partition maintenance across
 * SQL Server 2017, 2019, 2022 and 2025: plan, creation via {@code NEXT USED} +
 * {@code SPLIT RANGE}, expiry via {@code SWITCH PARTITION} + {@code MERGE RANGE},
 * {@code ARCHIVE}, {@code DROP}, {@code datetime2}/{@code datetimeoffset} keys,
 * non-empty last partition {@code moveRows}, and lock timeout ({@code 1222}).
 */
class SqlServerPartitionMaintenanceDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2019-latest", "mcr.microsoft.com/mssql/server:2022-latest",
			"mcr.microsoft.com/mssql/server:2025-latest" })
	void plansAppliesSplitsSwitchesMergesAndArchivesAcrossVersions(String image) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()) {
			container.start();
			String dbName = "PART_MAINT_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
			try (Connection master = container.createConnection(""); Statement st = master.createStatement()) {
				st.execute("CREATE DATABASE [" + dbName + "]");
			}
			SQLServerDataSource ds = dataSource(container, dbName);
			Path workDir = Files.createTempDirectory(directory, "ver-");
			verifyCoreLifecycle(ds, workDir);
			if (image.contains("2022")) {
				verifyDateTimeTypesAndMoveRows(ds, Files.createTempDirectory(directory, "dt-"));
				verifyLockTimeoutAndRunLock(ds, Files.createTempDirectory(directory, "lock-"));
				verifyDropAndCustomFileGroup(ds, container, dbName, Files.createTempDirectory(directory, "drop-"));
			}
		}
	}

	private static SQLServerDataSource dataSource(MSSQLServerContainer container, String dbName) {
		SQLServerDataSource ds = new SQLServerDataSource();
		ds.setURL(container.getJdbcUrl() + ";databaseName=" + dbName);
		ds.setUser(container.getUsername());
		ds.setPassword(container.getPassword());
		return ds;
	}

	private static void verifyCoreLifecycle(SQLServerDataSource ds, Path workDir) throws Exception {
		ZoneId tokyo = ZoneId.of("Asia/Tokyo");
		LocalDate currentMonth = LocalDate.now(tokyo).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String expiredStaging = "orders_x" + mMinus3.toString().replace("-", "");

		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("CREATE SCHEMA archive");
			sql.execute("CREATE PARTITION FUNCTION pf_orders (date) AS RANGE RIGHT FOR VALUES ('" + mMinus3 + "', '"
					+ mMinus2 + "', '" + mMinus1 + "', '" + currentMonth + "')");
			sql.execute("CREATE PARTITION SCHEME ps_orders AS PARTITION pf_orders ALL TO ([PRIMARY])");
			sql.execute("CREATE TABLE dbo.orders ("
					+ "id int NOT NULL, created_at date NOT NULL, note nvarchar(50), "
					+ "CONSTRAINT pk_orders PRIMARY KEY CLUSTERED (id, created_at)"
					+ ") ON ps_orders (created_at)");
			sql.execute("CREATE INDEX ix_orders_note ON dbo.orders (note) ON ps_orders (created_at)");
			sql.execute("INSERT INTO dbo.orders VALUES (1, '" + mMinus3.plusDays(10) + "', N'old')");
			sql.execute("INSERT INTO dbo.orders VALUES (2, '" + currentMonth.plusDays(5) + "', N'cur')");

			long objectIdBefore = queryLong(sql, "SELECT OBJECT_ID('dbo.orders')");

			File policyFile = workDir.resolve("policy.yaml").toFile();
			Files.writeString(policyFile.toPath(), """
					policies:
					  - id: orders-monthly
					    table: dbo.orders
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    ahead: 1
					    retention:
					      months: 1
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      maxPerRun: 1
					      archive:
					        schema: archive
					""", StandardCharsets.UTF_8);

			File planFile = workDir.resolve("plan.json").toFile();
			File runDir = workDir.resolve("runs").toFile();
			Instant now = Instant.now();

			// 1. Plan
			PlanPartitionMaintenanceCommand planCmd = new PlanPartitionMaintenanceCommand();
			planCmd.setDataSource(ds);
			planCmd.setPolicyFile(policyFile);
			planCmd.setOutputFile(planFile);
			planCmd.setRunDirectory(runDir);
			planCmd.setBaseTime(now);
			planCmd.run();
			PartitionPolicyResult pr = planCmd.getResult().results().getFirst();
			assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
			assertEquals(2, pr.plan().creates().size(), () -> pr.plan().creates().toString());
			assertEquals(1, pr.plan().detaches().size(), () -> pr.plan().detaches().toString());

			// 2. Apply (create + detach via SWITCH & MERGE)
			ApplyPartitionMaintenanceCommand applyCmd = new ApplyPartitionMaintenanceCommand();
			applyCmd.setDataSource(ds);
			applyCmd.setPolicyFile(policyFile);
			applyCmd.setApprovedPlanFile(planFile);
			applyCmd.setRunDirectory(runDir);
			applyCmd.setAllowedExpiryOperations(Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.ARCHIVE));
			applyCmd.run();
			PartitionParentApplyResult applyResult = applyCmd.getResult().results().getFirst();
			assertEquals(PartitionParentApplyResult.Status.APPLIED, applyResult.status(),
					() -> applyResult.toString());
			assertNotNull(applyResult.expiry());
			assertEquals(PartitionExpiryResult.Status.APPLIED, applyResult.expiry().status(),
					() -> applyResult.expiry().toString());

			assertEquals(objectIdBefore, queryLong(sql, "SELECT OBJECT_ID('dbo.orders')"));
			assertEquals(1, queryLong(sql, "SELECT COUNT(*) FROM dbo.orders"));
			assertEquals(1, queryLong(sql, "SELECT COUNT(*) FROM dbo." + expiredStaging));
			assertEquals(-1, queryLong(sql, "SELECT @@LOCK_TIMEOUT"));

			// 3. Re-plan and ARCHIVE
			File planFile2 = workDir.resolve("plan2.json").toFile();
			PlanPartitionMaintenanceCommand planCmd2 = new PlanPartitionMaintenanceCommand();
			planCmd2.setDataSource(ds);
			planCmd2.setPolicyFile(policyFile);
			planCmd2.setOutputFile(planFile2);
			planCmd2.setRunDirectory(runDir);
			planCmd2.run();

			ApplyPartitionMaintenanceCommand archiveCmd = new ApplyPartitionMaintenanceCommand();
			archiveCmd.setDataSource(ds);
			archiveCmd.setPolicyFile(policyFile);
			archiveCmd.setApprovedPlanFile(planFile2);
			archiveCmd.setRunDirectory(runDir);
			archiveCmd.setAllowedExpiryOperations(Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.ARCHIVE));
			archiveCmd.run();
			assertEquals(1, queryLong(sql, "SELECT COUNT(*) FROM archive." + expiredStaging));
		}
	}

	private static void verifyDateTimeTypesAndMoveRows(SQLServerDataSource ds, Path workDir) throws Exception {
		ZoneId tokyo = ZoneId.of("Asia/Tokyo");
		LocalDate currentMonth = LocalDate.now(tokyo).withDayOfMonth(1);
		LocalDate prevMonth = currentMonth.minusMonths(1);
		LocalDate nextMonth = currentMonth.plusMonths(1);

		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			// datetime2(3) with a future row in the last partition (>= nextMonth)
			sql.execute("CREATE PARTITION FUNCTION pf_dt2 (datetime2(3)) AS RANGE RIGHT FOR VALUES ('" + prevMonth
					+ "T00:00:00', '" + currentMonth + "T00:00:00')");
			sql.execute("CREATE PARTITION SCHEME ps_dt2 AS PARTITION pf_dt2 ALL TO ([PRIMARY])");
			sql.execute("CREATE TABLE dbo.events_dt2 (id int NOT NULL, created_at datetime2(3) NOT NULL) "
					+ "ON ps_dt2 (created_at)");
			sql.execute("INSERT INTO dbo.events_dt2 VALUES (1, '" + nextMonth.plusDays(2) + "T12:00:00')");

			// datetimeoffset(0)
			sql.execute("CREATE PARTITION FUNCTION pf_dto (datetimeoffset(0)) AS RANGE RIGHT FOR VALUES ('" + prevMonth
					+ "T00:00:00+09:00', '" + currentMonth + "T00:00:00+09:00')");
			sql.execute("CREATE PARTITION SCHEME ps_dto AS PARTITION pf_dto ALL TO ([PRIMARY])");
			sql.execute("CREATE TABLE dbo.events_dto (id int NOT NULL, created_at datetimeoffset(0) NOT NULL) "
					+ "ON ps_dto (created_at)");

			// Without moveRows, future row stops events_dt2 with DEFAULT_PARTITION_HAS_ROWS
			File noMovePolicy = workDir.resolve("no-move.yaml").toFile();
			Files.writeString(noMovePolicy.toPath(), """
					policies:
					  - id: dt2-monthly
					    table: dbo.events_dt2
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    ahead: 1
					""", StandardCharsets.UTF_8);
			PlanPartitionMaintenanceCommand blockedPlan = new PlanPartitionMaintenanceCommand();
			blockedPlan.setDataSource(ds);
			blockedPlan.setPolicyFile(noMovePolicy);
			blockedPlan.setFailOnProblems(false);
			blockedPlan.run();
			PartitionPolicyResult blocked = blockedPlan.getResult().results().getFirst();
			assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, blocked.status(),
					() -> blocked.issues().toString());
			assertTrue(blocked.issues().stream()
					.anyMatch(i -> i.code() == PartitionPlanIssue.Code.DEFAULT_PARTITION_HAS_ROWS));

			// With moveRows + maxRows, both datetime2 (moving future row) and datetimeoffset succeed
			File movePolicy = workDir.resolve("move.yaml").toFile();
			Files.writeString(movePolicy.toPath(), """
					policies:
					  - id: dt2-monthly
					    table: dbo.events_dt2
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    ahead: 1
					    defaultPartition:
					      moveRows: true
					      maxRows: 100
					  - id: dto-monthly
					    table: dbo.events_dto
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    ahead: 1
					""", StandardCharsets.UTF_8);
			File planFile = workDir.resolve("move-plan.json").toFile();
			File runDir = workDir.resolve("move-runs").toFile();
			PlanPartitionMaintenanceCommand planCmd = new PlanPartitionMaintenanceCommand();
			planCmd.setDataSource(ds);
			planCmd.setPolicyFile(movePolicy);
			planCmd.setOutputFile(planFile);
			planCmd.setRunDirectory(runDir);
			planCmd.run();

			ApplyPartitionMaintenanceCommand applyCmd = new ApplyPartitionMaintenanceCommand();
			applyCmd.setDataSource(ds);
			applyCmd.setPolicyFile(movePolicy);
			applyCmd.setApprovedPlanFile(planFile);
			applyCmd.setRunDirectory(runDir);
			applyCmd.setAllowDefaultRowMove(true);
			applyCmd.run();
			for (PartitionParentApplyResult r : applyCmd.getResult().results()) {
				assertEquals(PartitionParentApplyResult.Status.APPLIED, r.status(), () -> r.toString());
			}
			assertEquals(1, queryLong(sql, "SELECT COUNT(*) FROM dbo.events_dt2"));
		}
	}

	private static void verifyLockTimeoutAndRunLock(SQLServerDataSource ds, Path workDir) throws Exception {
		ZoneId tokyo = ZoneId.of("Asia/Tokyo");
		LocalDate currentMonth = LocalDate.now(tokyo).withDayOfMonth(1);
		try (Connection setup = ds.getConnection(); Statement sql = setup.createStatement()) {
			sql.execute("CREATE PARTITION FUNCTION pf_lock (date) AS RANGE RIGHT FOR VALUES ('" + currentMonth + "')");
			sql.execute("CREATE PARTITION SCHEME ps_lock AS PARTITION pf_lock ALL TO ([PRIMARY])");
			sql.execute("CREATE TABLE dbo.lock_test (id int NOT NULL, created_at date NOT NULL) ON ps_lock (created_at)");
			sql.execute("INSERT INTO dbo.lock_test VALUES (1, '" + currentMonth + "')");
		}
		File policyFile = workDir.resolve("lock-policy.yaml").toFile();
		Files.writeString(policyFile.toPath(), """
				policies:
				  - id: lock-monthly
				    table: dbo.lock_test
				    interval: MONTH
				    timeZone: Asia/Tokyo
				    ahead: 0
				""", StandardCharsets.UTF_8);
		File planFile = workDir.resolve("lock-plan.json").toFile();
		File runDir = workDir.resolve("lock-runs").toFile();
		PlanPartitionMaintenanceCommand planCmd = new PlanPartitionMaintenanceCommand();
		planCmd.setDataSource(ds);
		planCmd.setPolicyFile(policyFile);
		planCmd.setOutputFile(planFile);
		planCmd.setRunDirectory(runDir);
		planCmd.run();

		// Hold an uncommitted lock on dbo.lock_test so SPLIT RANGE hits SQL Server error 1222 (LOCK_TIMEOUT)
		try (Connection blocker = ds.getConnection()) {
			blocker.setAutoCommit(false);
			try (Statement st = blocker.createStatement()) {
				st.execute("UPDATE dbo.lock_test SET id = id WHERE id = 1");
			}
			ApplyPartitionMaintenanceCommand applyCmd = new ApplyPartitionMaintenanceCommand();
			applyCmd.setDataSource(ds);
			applyCmd.setPolicyFile(policyFile);
			applyCmd.setApprovedPlanFile(planFile);
			applyCmd.setRunDirectory(runDir);
			applyCmd.setLockTimeout(Duration.ofMillis(500));
			try {
				applyCmd.run();
			} catch (Exception ignored) {
				// Expected CommandException when apply fails with LOCK_TIMEOUT
			}
			PartitionParentApplyResult r = applyCmd.getResult().results().getFirst();
			assertEquals(PartitionParentApplyResult.Status.FAILED, r.status(), () -> r.toString());
			assertEquals(PartitionApplySupport.FailureKind.LOCK_TIMEOUT, r.failureKind(), () -> r.toString());
			blocker.rollback();
		}

		// Hold sp_getapplock on the same resource so another run gets DEFERRED_CONCURRENT
		long objectId;
		try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
			objectId = queryLong(st, "SELECT OBJECT_ID('dbo.lock_test')");
		}
		try (Connection holder = ds.getConnection()) {
			holder.setAutoCommit(false);
			try (Statement st = holder.createStatement()) {
				st.execute("BEGIN TRANSACTION");
				st.execute("EXEC sp_getapplock @Resource = 'sqlapp:partition:" + objectId
						+ "', @LockMode = 'Exclusive', @LockOwner = 'Transaction', @LockTimeout = 0");
			}
			ApplyPartitionMaintenanceCommand concurrentCmd = new ApplyPartitionMaintenanceCommand();
			concurrentCmd.setDataSource(ds);
			concurrentCmd.setPolicyFile(policyFile);
			concurrentCmd.setApprovedPlanFile(planFile);
			concurrentCmd.setRunDirectory(runDir);
			try {
				concurrentCmd.run();
			} catch (Exception ignored) {
				// Expected CommandException when deferred
			}
			PartitionParentApplyResult r = concurrentCmd.getResult().results().getFirst();
			assertEquals(PartitionParentApplyResult.Status.DEFERRED_CONCURRENT, r.status(), () -> r.toString());
			holder.rollback();
		}
	}

	private static void verifyDropAndCustomFileGroup(SQLServerDataSource ds, MSSQLServerContainer container,
			String dbName, Path workDir) throws Exception {
		ZoneId tokyo = ZoneId.of("Asia/Tokyo");
		LocalDate currentMonth = LocalDate.now(tokyo).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String staging = "fg_orders_x" + mMinus3.toString().replace("-", "") + "000000";

		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("ALTER DATABASE [" + dbName + "] ADD FILEGROUP [FG_CUSTOM]");
			sql.execute("ALTER DATABASE [" + dbName + "] ADD FILE (NAME = N'fg_custom_file', FILENAME = N'/var/opt/mssql/data/"
					+ dbName + "_custom.ndf', SIZE = 8MB) TO FILEGROUP [FG_CUSTOM]");
			sql.execute("CREATE PARTITION FUNCTION pf_fg (datetime) AS RANGE RIGHT FOR VALUES ('" + mMinus3
					+ "T00:00:00', '" + mMinus2 + "T00:00:00', '" + mMinus1 + "T00:00:00', '" + currentMonth
					+ "T00:00:00')");
			sql.execute("CREATE PARTITION SCHEME ps_fg AS PARTITION pf_fg ALL TO ([PRIMARY])");
			sql.execute("CREATE TABLE dbo.fg_orders (id int NOT NULL, created_at datetime NOT NULL) ON ps_fg (created_at)");
			sql.execute("INSERT INTO dbo.fg_orders VALUES (1, '" + mMinus3.plusDays(2) + "T10:00:00')");

			File policyFile = workDir.resolve("fg-policy.yaml").toFile();
			Files.writeString(policyFile.toPath(), """
					policies:
					  - id: fg-monthly
					    table: dbo.fg_orders
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    ahead: 1
					    fileGroup: FG_CUSTOM
					    retention:
					      months: 1
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      maxPerRun: 1
					      drop:
					        after:
					          days: 1
					""", StandardCharsets.UTF_8);

			File planFile = workDir.resolve("fg-plan.json").toFile();
			File runDir = workDir.resolve("fg-runs").toFile();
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
			applyCmd.setAllowedExpiryOperations(Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.DROP));
			applyCmd.run();

			// Verify new partition landed on FG_CUSTOM
			assertTrue(queryLong(sql,
					"SELECT COUNT(*) FROM sys.destination_data_spaces dds "
							+ "JOIN sys.partition_schemes ps ON ps.data_space_id = dds.partition_scheme_id "
							+ "JOIN sys.filegroups fg ON fg.data_space_id = dds.data_space_id "
							+ "WHERE ps.name = 'ps_fg' AND fg.name = 'FG_CUSTOM'") >= 1);
			assertEquals(1, queryLong(sql, "SELECT COUNT(*) FROM dbo." + staging));

			// Advance baseTime by 2 days (within clock skew? No, use DROP with 2-day-old confirmedAt in plan2)
			// Instead, backdate confirmedAt in the run record by 2 days so DROP runs immediately with live clock
			try (var stream = Files.walk(runDir.toPath())) {
				for (Path file : stream.filter(p -> p.toString().endsWith(".json")).toList()) {
					String content = Files.readString(file, StandardCharsets.UTF_8);
					if (content.contains(staging)) {
						String twoDaysAgo = Instant.now().minus(Duration.ofDays(2)).toString();
						content = content.replaceAll("\"confirmedAt\"\\s*:\\s*\"[^\"]+\"",
								"\"confirmedAt\" : \"" + twoDaysAgo + "\"");
						Files.writeString(file, content, StandardCharsets.UTF_8);
					}
				}
			}

			File planFile2 = workDir.resolve("fg-plan2.json").toFile();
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
			dropCmd.setAllowedExpiryOperations(Set.of(PartitionExpiry.Action.DETACH, PartitionExpiry.Action.DROP));
			dropCmd.run();

			// Verify staging table was dropped
			assertEquals(0, queryLong(sql, "SELECT COUNT(*) FROM sys.tables WHERE name = '" + staging + "'"));
		}
	}

	private static long queryLong(Statement sql, String query) throws SQLException {
		try (ResultSet rs = sql.executeQuery(query)) {
			assertTrue(rs.next());
			return rs.getLong(1);
		}
	}
}
