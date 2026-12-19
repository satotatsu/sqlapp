/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.exceptions.CommandException;
import com.zaxxer.hikari.HikariDataSource;

/** Opt-in Oracle command tests; all names are unique in a dedicated test owner. */
@EnabledIfEnvironmentVariable(named = "SQLAPP_TEST_ORACLE_MODELS_URL", matches = ".+")
class OracleMigrationModelsIntegrationTest {
	@TempDir Path directory;

	private ExecuteMigrationModelsCommand command(HikariDataSource database, String yaml)
			throws Exception {
		var file = directory.resolve("models.yaml");
		Files.writeString(file, yaml);
		var command = new ExecuteMigrationModelsCommand();
		command.setConfigurationFile(file.toFile());
		command.setDataSource(database);
		command.setCloseDataSource(false);
		return command;
	}

	private void sql(HikariDataSource database, String sql) throws Exception {
		try (var c = database.getConnection();
				var s = c.createStatement()) {
			s.execute(sql);
		}
	}

	private java.math.BigDecimal scalar(HikariDataSource database, String sql) throws Exception {
		try (var c = database.getConnection();
				var s = c.createStatement();
				var r = s.executeQuery(sql)) {
			r.next();
			return r.getBigDecimal(1);
		}
	}

	@Test
	void buildsFixturesTablesIncrementalViewsAndReportsIndependentPublication() throws Exception {
		try (var database = new HikariDataSource()) {
			database.setJdbcUrl(System.getenv("SQLAPP_TEST_ORACLE_MODELS_URL"));
			database.setUsername(System.getenv("SQLAPP_TEST_ORACLE_MODELS_USER"));
			database.setPassword(System.getenv("SQLAPP_TEST_ORACLE_MODELS_PASSWORD"));
			database.setMaximumPoolSize(1);
			String
					suffix =
							UUID.randomUUID()
									.toString()
									.replace("-", "")
									.substring(0, 12)
									.toUpperCase(java.util.Locale.ROOT),
					raw = "RAW_" + suffix,
					staged = "STAGED_" + suffix,
					fact = "FACT_" + suffix,
					total = "TOTAL_" + suffix;
			sql(
					database,
					"CREATE TABLE "
							+ raw
							+ "(ID NUMBER(10,0) NOT NULL PRIMARY KEY,AMOUNT NUMBER(8,2),LABEL NVARCHAR2(8))");
			sql(database, "INSERT INTO " + raw + " VALUES(1,10.25,N'漢字')");
			String yaml =
					"""
					sources:
					  - name: raw
					    table: %s
					models:
					  - name: %s
					    materialized: table
					    query: SELECT ID,AMOUNT,LABEL FROM /*$source('raw')*/raw
					  - name: %s
					    materialized: incremental
					    columns:
					      - {name: ID, type: INT, notNull: true}
					      - {name: AMOUNT, type: "DECIMAL(8,2)"}
					      - {name: LABEL, type: NVARCHAR(8)}
					    primaryKey: [ID]
					    query: SELECT ID,AMOUNT,LABEL FROM /*$ref('%s')*/staged
					    dataTests:
					      - expression: AMOUNT > 0
					      - acceptedValues: {column: LABEL, values: [漢字]}
					      - relationships: {column: ID, to: '%s', field: ID}
					      - rowCount: {min: 1}
					  - name: %s
					    query: SELECT SUM(AMOUNT) AS AMOUNT FROM /*$ref('%s')*/fact
					unitTests:
					  - name: fixture
					    model: %s
					    given:
					      raw:
					        columns: [ID, AMOUNT, LABEL]
					        rows: [[1, 10.25, 漢字]]
					    expect:
					      rows: [[1, 10.25, 漢字]]
					"""
							.formatted(raw, staged, fact, staged, staged, total, fact, staged);
			var first = command(database, yaml);
			first.run();
			assertTrue(first.getResult().isSuccess());
			assertFalse(first.getResult().transactional());
			sql(database, "UPDATE " + raw + " SET AMOUNT=20.25");
			sql(database, "INSERT INTO " + raw + " VALUES(2,30.50,N'漢字')");
			command(database, yaml).run();
			assertEquals(
					0,
					new java.math.BigDecimal("50.75")
							.compareTo(scalar(database, "SELECT AMOUNT FROM \"" + total + "\"")));
			sql(database, "UPDATE " + raw + " SET AMOUNT=40.25 WHERE ID=1");
			var failed = command(database, yaml.replace("min: 1", "min: 3"));
			assertThrows(CommandException.class, failed::run);
			assertFalse(failed.getResult().transactional());
			assertEquals(
					MigrationModelRunner.Status.SUCCESS,
					failed.getResult().models().getFirst().status());
			assertEquals(
					0,
					new java.math.BigDecimal("40.25")
							.compareTo(
									scalar(
											database,
											"SELECT AMOUNT FROM \"" + fact + "\" WHERE ID=1")));
			String changed =
					yaml.replace(
							"SELECT ID,AMOUNT,LABEL FROM /*$ref('",
							"SELECT ID,AMOUNT+0 AS AMOUNT,LABEL FROM /*$ref('");
			assertThrows(IllegalStateException.class, () -> command(database, changed).run());
			var refresh = command(database, changed);
			refresh.setFullRefresh(true);
			refresh.run();
			assertTrue(refresh.getResult().isSuccess());
		}
	}
}
