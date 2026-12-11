/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

class TransferSourceCaseResolutionTest {
	@Test
	void resolvesNativeCaseInsensitiveNamesAndMappingsUsingTheCapturedSchemaPolicy() {
		var schema = new Schema("work").setCatalogName("def").setCaseSensitive(false);
		schema.getTables().add(new Table("model_output"));
		assertEquals("model_output",
				TransferSchemaOnlyPreparation.select(schema, List.of("MODEL_OUTPUT")).getFirst().getName());
		assertEquals("model_output",
				TransferSchemaOnlyPreparation.select(schema, List.of("DEF.WORK.MODEL_OUTPUT")).getFirst().getName());
		assertThrows(IllegalArgumentException.class,
				() -> TransferSchemaOnlyPreparation.select(schema, List.of("MODEL_OUTPUT", "model_output")));
		var mapping = new TransferNameMappingIO.Configuration(1,
				java.util.Map.of("MODEL_OUTPUT", new TransferNameMappingIO.TableMapping(null, null, true)));
		assertEquals("model_output",
				TransferNameMappingProjection.mappingSources(schema, mapping).get("MODEL_OUTPUT").getName());
	}

	@Test
	void preservesCaseSensitiveIdentityInsteadOfGuessingAnAlias() {
		var schema = new Schema("work").setCaseSensitive(true);
		schema.getTables().add(new Table("model_output"));
		schema.getTables().add(new Table("MODEL_OUTPUT"));
		assertEquals("MODEL_OUTPUT",
				TransferSchemaOnlyPreparation.select(schema, List.of("MODEL_OUTPUT")).getFirst().getName());
		assertThrows(IllegalArgumentException.class,
				() -> TransferSchemaOnlyPreparation.select(schema, List.of("Model_Output")));
	}
}
