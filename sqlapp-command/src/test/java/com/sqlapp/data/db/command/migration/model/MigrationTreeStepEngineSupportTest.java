/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelPlan;
import com.sqlapp.data.schemas.migration.MigrationTransformPlan;
import com.sqlapp.data.schemas.migration.MigrationTreeStep;

/** Engines without verified tree-step support reject a run before any change. */
class MigrationTreeStepEngineSupportTest {

	MigrationTransformPlan plan() {
		var table = new Table("target");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		var models = MigrationModelPlan.of(
				List.of(new MigrationModel("first", null, "SELECT 1 AS id", MigrationModel.Materialization.TABLE,
						Map.of())),
				List.of());
		var step = new MigrationTreeStep("step", "1", List.of("first"),
				List.of(MigrationTreeStep.TableName.of(null, "target")), MigrationTreeStep.Replacement.APPEND,
				List.of(table), (session, context) -> fail("must not run"));
		return MigrationTransformPlan.of(models, List.of(step));
	}

	@Test
	void transactionalEngineWithoutSupportRejectsBeforeBuilding() throws Exception {
		try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:")) {
			var failure = assertThrows(IllegalArgumentException.class,
					() -> MigrationModelRunner.run(duckdb, plan(), MigrationModelRunner.Options.DEFAULT));
			assertTrue(failure.getMessage().contains("tree steps"), failure.getMessage());
			assertTrue(duckdb.getAutoCommit());
			try (var rows = duckdb.createStatement().executeQuery(
					"SELECT count(*) FROM information_schema.tables WHERE table_name = 'first'")) {
				rows.next();
				assertEquals(0, rows.getInt(1));
			}
		}
	}

	@Test
	void nontransactionalEngineRejectsBeforeBuilding() throws Exception {
		try (Connection hsql = DriverManager.getConnection("jdbc:hsqldb:mem:" + UUID.randomUUID(), "SA", "")) {
			var failure = assertThrows(IllegalArgumentException.class,
					() -> MigrationModelRunner.run(hsql, plan(), MigrationModelRunner.Options.DEFAULT));
			assertTrue(failure.getMessage().contains("Tree steps"), failure.getMessage());
		}
	}
}
