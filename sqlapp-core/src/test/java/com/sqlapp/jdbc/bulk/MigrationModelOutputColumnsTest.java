/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;

class MigrationModelOutputColumnsTest {
	private final MigrationModel model = new MigrationModel("output", null, "SELECT 1",
			MigrationModel.Materialization.TABLE, Map.of(),
			List.of(new MigrationModelColumn("id", DataType.INT, null, null, false),
					new MigrationModelColumn("Name", DataType.VARCHAR, 20L, null, false)),
			List.of());

	@Test
	void populatesIndependentSchemaColumnsWithoutAddingPhysicalKeys() {
		var table = new com.sqlapp.data.schemas.Table("stage");
		var keyed = new MigrationModel(model.name(), model.schemaName(), model.sql(), model.materialization(),
				model.parameters(), model.columns(), List.of("id"));
		MigrationModelOutputColumns.populate(keyed, table);
		assertTrue(table.getColumns().get("id").getDataType() == DataType.INT);
		assertTrue(table.getColumns().get("id").isNotNull());
		assertTrue(table.getColumns().get("Name").getLength().equals(20L));
		assertTrue(!table.getColumns().get("Name").isNotNull());
		assertTrue(table.getConstraints().isEmpty());
		table.getColumns().get("Name").setLength(5L);
		assertTrue(model.columns().get(1).length().equals(20L));
		assertThrows(IllegalArgumentException.class, () -> MigrationModelOutputColumns.populate(model, table));
	}

	@Test
	void acceptsReorderedCompleteColumns() {
		assertDoesNotThrow(() -> MigrationModelOutputColumns.validate(model, List.of("Name", "id"), true));
	}

	@Test
	void preservesEngineCaseRules() {
		assertDoesNotThrow(() -> MigrationModelOutputColumns.validate(model, List.of("ID", "name"), false));
		var failure = assertThrows(IllegalArgumentException.class,
				() -> MigrationModelOutputColumns.validate(model, List.of("ID", "name"), true));
		assertTrue(failure.getMessage().contains("Missing: [id, Name]"));
		assertTrue(failure.getMessage().contains("Not declared: [ID, name]"));
	}

	@Test
	void reportsMissingExtraAndDuplicateLabelsTogether() {
		var failure = assertThrows(IllegalArgumentException.class,
				() -> MigrationModelOutputColumns.validate(model, List.of("id", "ID", "extra"), false));
		assertTrue(failure.getMessage().contains("Missing: [Name]"));
		assertTrue(failure.getMessage().contains("Not declared: [extra]"));
		assertTrue(failure.getMessage().contains("Duplicated: [id, ID]"));
	}

	@Test
	void rejectsExactDuplicatesEvenWithCaseSensitiveMatching() {
		assertThrows(IllegalArgumentException.class,
				() -> MigrationModelOutputColumns.validate(model, List.of("id", "id", "Name"), true));
	}

	@Test
	void doesNotInferDeclarationsForUncontractedModels() {
		var undeclared = new MigrationModel("view", "SELECT 1", MigrationModel.Materialization.VIEW);
		assertDoesNotThrow(() -> MigrationModelOutputColumns.validate(undeclared, List.of("expression"), true));
	}
}
