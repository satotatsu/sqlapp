package com.sqlapp.data.db.command.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.command.test.AbstractDbCommandTest;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult.Status;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.exceptions.CommandException;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Runs the command on HSQLDB, which has no partition maintenance: the tables
 * are read and resolved, and the plan reports what is not supported.
 */
class PlanPartitionMaintenanceCommandTest extends AbstractDbCommandTest {

	@TempDir
	Path directory;

	private File policies(String yaml) throws Exception {
		Path file = directory.resolve("policies.yaml");
		Files.writeString(file, yaml, StandardCharsets.UTF_8);
		return file.toFile();
	}

	private PlanPartitionMaintenanceCommand command(File policyFile) {
		PlanPartitionMaintenanceCommand command = new PlanPartitionMaintenanceCommand();
		command.setDataSource(newDataSource());
		command.setPolicyFile(policyFile);
		command.setOutputFile(directory.resolve("out/plan.json").toFile());
		command.setBaseTime(Instant.parse("2026-12-05T01:00:00Z"));
		return command;
	}

	@Test
	void writesThePlanAndFailsWhenAPolicyHasProblems() throws Exception {
		HikariDataSource ds = newInternalDataSource();
		try {
			this.dropTables(ds, "PART_EVENTS");
			this.executeSql(ds, "CREATE TABLE PART_EVENTS (ID INT PRIMARY KEY, CREATED DATE)");
			File file = policies("""
					policies:
					  - id: events
					    table: PUBLIC.PART_EVENTS
					    interval: MONTH
					    timeZone: Asia/Tokyo
					  - id: missing
					    table: PUBLIC.PART_MISSING
					    interval: MONTH
					    timeZone: Asia/Tokyo
					""");
			PlanPartitionMaintenanceCommand command = command(file);
			CommandException e = assertThrows(CommandException.class, command::run);
			assertTrue(e.getMessage().contains("unsupported 1, validation failed 1"), e.getMessage());
			// the table is read and resolved; HSQLDB has no partition maintenance
			assertEquals(Status.UNSUPPORTED, command.getResult().results().get(0).status());
			assertEquals("PUBLIC", command.getResult().results().get(0).schemaName());
			assertEquals(Status.VALIDATION_FAILED, command.getResult().results().get(1).status());
			String json = Files.readString(directory.resolve("out/plan.json"), StandardCharsets.UTF_8);
			assertTrue(json.contains("\"baseTime\" : \"2026-12-05T01:00:00Z\""), json);
			assertTrue(json.contains("\"code\" : \"TABLE_NOT_FOUND\""), json);
			assertTrue(json.contains("\"productName\" : \"HSQL Database Engine\""), json);
		} finally {
			this.dropTables(ds, "PART_EVENTS");
			ds.close();
		}
	}

	/** Partitions can be in another schema than their parent. */
	@Test
	void readsTablesOfEverySchemaAndDetailsOfThePolicyTablesOnly() throws Exception {
		HikariDataSource ds = newInternalDataSource();
		try (Connection connection = ds.getConnection()) {
			this.executeSql(ds, "CREATE SCHEMA PART_CHILDREN");
			this.executeSql(ds, "CREATE TABLE PART_CHILDREN.PART_CHILD (ID INT, CREATED DATE)");
			this.executeSql(ds, "CREATE TABLE PART_EVENTS (ID INT PRIMARY KEY, CREATED DATE)");
			PartitionPolicy policy = new PartitionPolicy("events", "PUBLIC", "PART_EVENTS", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, null, null);
			Catalog catalog = new PlanPartitionMaintenanceCommand().readCatalog(connection,
					DialectResolver.getInstance().getDialect(connection), List.of(policy));
			Table child = catalog.getSchemas().get("PART_CHILDREN").getTables().get("PART_CHILD");
			assertNotNull(child);
			assertTrue(child.getColumns().isEmpty());
			Table parent = catalog.getSchemas().get("PUBLIC").getTables().get("PART_EVENTS");
			assertEquals(2, parent.getColumns().size());
		} finally {
			this.executeSql(ds, "DROP TABLE PART_CHILDREN.PART_CHILD IF EXISTS");
			this.executeSql(ds, "DROP SCHEMA PART_CHILDREN IF EXISTS");
			this.dropTables(ds, "PART_EVENTS");
			ds.close();
		}
	}

	@Test
	void doesNotFailWhenAskedNotTo() throws Exception {
		File file = policies("""
				policies:
				  - id: missing
				    table: PUBLIC.PART_MISSING
				    interval: DAY
				    timeZone: UTC
				""");
		PlanPartitionMaintenanceCommand command = command(file);
		command.setFailOnProblems(false);
		command.run();
		assertEquals(Status.VALIDATION_FAILED, command.getResult().results().get(0).status());
	}

	@Test
	void doesNotConnectWhenThePolicyFileHasErrors() throws Exception {
		File file = policies("""
				policies:
				  - id: bad
				    table: events
				    interval: YEAR
				    timeZone: UTC
				""");
		PlanPartitionMaintenanceCommand command = new PlanPartitionMaintenanceCommand();
		command.setPolicyFile(file);
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains("policies[0].interval"), e.getMessage());
	}
}
