package com.sqlapp.data.db.command.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.command.test.AbstractDbCommandTest;
import com.sqlapp.data.db.partition.PartitionParentApplyResult.Status;
import com.sqlapp.exceptions.CommandException;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Runs the command on HSQLDB, which cannot apply partition maintenance: the run
 * is recorded, nothing is applied, and the command fails.
 */
class ApplyPartitionMaintenanceCommandTest extends AbstractDbCommandTest {

	@TempDir
	Path directory;

	private File policies() throws Exception {
		Path file = directory.resolve("config/policies.yaml");
		Files.createDirectories(file.getParent());
		Files.writeString(file, """
				policies:
				  - id: events
				    table: PUBLIC.PART_APPLY_EVENTS
				    interval: MONTH
				    timeZone: Asia/Tokyo
				""", StandardCharsets.UTF_8);
		return file.toFile();
	}

	@Test
	void recordsTheRunNextToThePolicyFileAndFailsWhenNothingCanBeApplied() throws Exception {
		HikariDataSource ds = newInternalDataSource();
		try {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			this.executeSql(ds, "CREATE TABLE PART_APPLY_EVENTS (ID INT PRIMARY KEY, CREATED DATE)");
			ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
			command.setDataSource(newDataSource());
			command.setPolicyFile(policies());
			command.setLockTimeout(Duration.ofSeconds(5));
			CommandException e = assertThrows(CommandException.class, command::run);
			assertTrue(e.getMessage().contains("not fully applied"), e.getMessage());
			assertEquals(Status.NOT_APPLIED, command.getResult().results().getFirst().status());
			Path run = command.getRunRecordDirectory();
			assertTrue(run.startsWith(directory.resolve("config/partition-maintenance/runs")), run.toString());
			String json = Files.readString(run.resolve("run.json"), StandardCharsets.UTF_8);
			assertTrue(json.contains("\"FINISHED\""), json);
			assertFalse(json.contains("jdbc:"), json);
		} finally {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			ds.close();
		}
	}

	/**
	 * A failure to close the connection is a warning; it does not hide the result.
	 */
	@Test
	void keepsTheResultWhenTheConnectionCannotBeClosed() throws Exception {
		HikariDataSource ds = newInternalDataSource();
		try {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			this.executeSql(ds, "CREATE TABLE PART_APPLY_EVENTS (ID INT PRIMARY KEY, CREATED DATE)");
			DataSource real = newDataSource();
			DataSource failingClose = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
						Object value = invoke(method, real, args);
						if (method.getName().equals("getConnection")) {
							Connection connection = (Connection) value;
							return Proxy.newProxyInstance(getClass().getClassLoader(),
									new Class<?>[] { Connection.class }, (p, m, a) -> {
										if (m.getName().equals("close")) {
											connection.close();
											throw new SQLException("Connection is closed", "08003");
										}
										return invoke(m, connection, a);
									});
						}
						return value;
					});
			ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
			command.setDataSource(failingClose);
			command.setPolicyFile(policies());
			CommandException e = assertThrows(CommandException.class, command::run);
			assertTrue(e.getMessage().contains("not fully applied"), e.getMessage());
			assertEquals(Status.NOT_APPLIED, command.getResult().results().getFirst().status());
		} finally {
			this.dropTables(ds, "PART_APPLY_EVENTS");
			ds.close();
		}
	}

	private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (InvocationTargetException e) {
			throw e.getCause();
		}
	}

	@Test
	void appliesNothingWhenTheRunCannotBeRecorded() throws Exception {
		Path blocked = directory.resolve("blocked");
		Files.writeString(blocked, "not a directory");
		ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
		command.setDataSource(newDataSource());
		command.setPolicyFile(policies());
		command.setRunDirectory(blocked.toFile());
		RuntimeException e = assertThrows(RuntimeException.class, command::run);
		assertTrue(String.valueOf(e.getMessage()).contains("cannot be recorded")
				|| String.valueOf(e.getCause()).contains("cannot be recorded"), String.valueOf(e));
	}

	@Test
	void usesTheRunDirectorySet() throws Exception {
		ApplyPartitionMaintenanceCommand command = new ApplyPartitionMaintenanceCommand();
		command.setPolicyFile(policies());
		assertEquals(new File(directory.resolve("config").toFile(), "partition-maintenance/runs"),
				command.runDirectory());
		command.setRunDirectory(directory.resolve("records").toFile());
		assertEquals(directory.resolve("records").toFile(), command.runDirectory());
	}
}
