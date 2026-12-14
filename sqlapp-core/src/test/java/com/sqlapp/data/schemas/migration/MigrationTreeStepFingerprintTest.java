/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.migration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class MigrationTreeStepFingerprintTest {
	private MigrationTransformPlan plan(final Map<String, Object> parameters) {
		var models = MigrationModelPlan.of(List.of(
				new MigrationModel("summary", "SELECT * FROM /*$source('orders')*/x",
						MigrationModel.Materialization.VIEW)),
				List.of(MigrationModelSource.table("orders", "mart", "orders")));
		var step = new MigrationTreeStep("populate", "1", List.of(),
				List.of(MigrationTreeStep.TableName.of("mart", "orders")),
				MigrationTreeStep.Replacement.APPEND, List.of(), (session, context) -> {}, parameters, null);
		return MigrationTransformPlan.of(models, List.of(step));
	}

	@Test
	void scalarTypeChangesSelectTheStepAndItsDownstream() {
		for (var values : List.of(List.of(2, "2"), List.of(true, "true"), List.of(2, 2L))) {
			var first = plan(Map.of("factor", values.getFirst()));
			var changed = plan(Map.of("factor", values.getLast()));
			assertNotEquals(first.fingerprint(), changed.fingerprint());
			assertEquals(Set.of("populate", "summary"), changed.modifiedAndDownstream(first.nodeManifest()));
		}
	}

	@Test
	void nestedMapOrderDoesNotSelectAnUnchangedStep() {
		var nested = new LinkedHashMap<String, Object>();
		nested.put("second", Arrays.asList(2, null));
		nested.put("first", true);
		var reordered = new LinkedHashMap<String, Object>();
		reordered.put("first", true);
		reordered.put("second", Arrays.asList(2, null));
		var first = plan(Map.of("options", nested));
		var same = plan(Map.of("options", reordered));
		assertEquals(first.fingerprint(), same.fingerprint());
		assertEquals(Set.of(), same.modifiedAndDownstream(first.nodeManifest()));
	}

	@Test
	void nestedTypesAndListOrderRemainSignificant() {
		var first = plan(Map.of("options", Map.of("values", List.of(1, 2))));
		var typed = plan(Map.of("options", Map.of("values", List.of(1, "2"))));
		var reordered = plan(Map.of("options", Map.of("values", List.of(2, 1))));
		assertNotEquals(first.fingerprint(), typed.fingerprint());
		assertNotEquals(first.fingerprint(), reordered.fingerprint());
	}

	@Test
	void stringDelimitersCannotImpersonateAnotherParameter() {
		var first = plan(Map.of("a", "1, b=2"));
		var different = plan(Map.of("a", 1, "b", 2));
		assertNotEquals(first.fingerprint(), different.fingerprint());
	}
}
