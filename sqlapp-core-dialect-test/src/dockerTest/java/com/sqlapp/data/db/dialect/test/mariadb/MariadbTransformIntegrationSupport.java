/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mariadb.MariaDBContainer;
import com.sqlapp.data.db.dialect.test.MySqlFamilyTransformIntegrationSupport;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

/**
 * Each class owns a disposable MariaDB; no external connection settings are
 * read.
 */
abstract class MariadbTransformIntegrationSupport extends MySqlFamilyTransformIntegrationSupport {
	private MariaDBContainer mariadb;

	abstract String image();

	@BeforeAll
	void start() {
		mariadb = ReusableTestcontainers.configure(new MariaDBContainer(image()).withCommand(
				"--character-set-server=utf8mb4", "--collation-server=utf8mb4_nopad_bin", "--default-time-zone=+00:00",
				"--lower-case-table-names=" + lowerCaseTableNames(),
				"--sql-mode=STRICT_TRANS_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION")
				.withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true")
				.withUrlParam("useServerPrepStmts", "true"));
		ReusableTestcontainers.start(mariadb);
		try (var connection = connection()) {
			System.out.println("Transform test server: " + connection.getMetaData().getDatabaseProductVersion());
		} catch (SQLException failure) {
			throw new IllegalStateException(failure);
		}
	}

	@AfterAll
	void stop() {
		if (mariadb != null)
			ReusableTestcontainers.stop(mariadb);
	}

	@Override
	protected Connection connection() throws SQLException {
		return mariadb.createConnection("");
	}

	@Override
	protected javax.sql.DataSource dataSource() throws SQLException {
		var source = new org.mariadb.jdbc.MariaDbDataSource();
		source.setUrl(mariadb.getJdbcUrl());
		source.setUser(mariadb.getUsername());
		source.setPassword(mariadb.getPassword());
		return source;
	}

	@Test
	void distinguishesSqlNullDefaultsFromLiteralNullAndRejectsTemporalTables() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model("default_output", Materialization.TABLE);
			executor.materialize(connection, model, model.sql());
			executor.materialize(connection, model, "SELECT 2 AS id, NULL AS label");
			assertEquals(2, integer(connection, "SELECT id FROM default_output"));
			sql(connection, "ALTER TABLE default_output ALTER COLUMN label SET DEFAULT 'NULL'");
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(model)));
			var temporal = model("temporal_output", Materialization.TABLE);
			executor.materialize(connection, temporal, temporal.sql());
			sql(connection, "ALTER TABLE temporal_output ADD SYSTEM VERSIONING");
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(temporal)));
		}
	}

	@Test
	void floatInferencePreservesNativeValuesAndUnsafeModesFailBeforeCreatingOutput() throws Exception {
		try (var connection = connection()) {
			sql(connection, "CREATE TABLE float_input(v FLOAT) ENGINE=InnoDB");
			sql(connection, "INSERT INTO float_input VALUES(0.1),(1.5)");
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("float_output", "SELECT v FROM float_input", Materialization.TABLE);
			executor.materialize(connection, model, model.sql());
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM float_output o JOIN float_input i ON o.v=i.v"));
			sql(connection, "SET SESSION sql_mode=CONCAT(@@sql_mode,',EMPTY_STRING_IS_NULL')");
			var unsafe = new MigrationModel("unsafe_mode_output", "SELECT '' AS value", Materialization.TABLE);
			assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, unsafe, unsafe.sql()));
			assertEquals(0, integer(connection,
					"SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='unsafe_mode_output'"));
		}
	}
}
