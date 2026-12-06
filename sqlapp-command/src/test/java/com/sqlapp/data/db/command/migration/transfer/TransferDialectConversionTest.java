/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class TransferDialectConversionTest {
	@Test
	void oldPlanJsonRetainsItsOriginalApplicability() {
		var restored = new com.sqlapp.util.JsonConverter().getObjectMapper().readValue(
				"{\"fingerprint\":\"old\",\"statements\":[],\"warnings\":[],\"tables\":[],\"defaults\":[],\"sequences\":[]}",
				TransferSchemaPreparation.Plan.class);
		assertTrue(restored.applicable());
		assertTrue(restored.conversions().isEmpty());
	}

	@Test
	void readsOptionalConfigurationAndPreservesItWhenDefaultsAreEdited() {
		var config = new TransferJobConfigurationIO().validate("""
				formatVersion: 1
				source: source
				target: target
				tables: [orders]
				schemaMode: CREATE_MISSING
				targetConversion:
				  clickhouse:
				    indexes: {mode: SKIP_INDEX, type: minmax, granularity: 2}
				    tables:
				      orders: {orderBy: '(id)', partitionBy: 'id % 2'}
				sourceOptions:
				  clickhouse: {stringType: TEXT}
				""");
		assertEquals("SKIP_INDEX", config.targetConversion().clickhouse().settings("orders").get("indexMode"));
		assertEquals(config.targetConversion(), config.withDefaultConversion(null).targetConversion());
		assertEquals(config.sourceOptions(), config.withDefaultConversion(null).sourceOptions());
		assertThrows(IllegalArgumentException.class,
				() -> new TransferJobConfiguration.SkipIndexes(TransferJobConfiguration.IndexConversionMode.SKIP_INDEX,
						null, 1));
	}

	@Test
	void inapplicablePlansCannotExecuteAndCopiesRetainTheDecision() {
		var plan = new TransferSchemaPreparation.Plan("fingerprint", List.of(), List.of());
		plan = TransferSchemaPreparation.withConversions(plan, List.of(), false);
		assertFalse(TransferSchemaPreparation.withResults(new TransferSchemaPreparation.Plan("other", List.of()), plan)
				.applicable());
		var blocked = plan;
		assertThrows(TransferSchemaPreparation.ValidationException.class,
				() -> TransferSchemaPreparation.execute(null, blocked, p -> {
					fail("must not start");
				}));
	}
}
