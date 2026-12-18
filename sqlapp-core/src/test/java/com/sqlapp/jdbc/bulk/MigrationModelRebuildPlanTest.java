/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MigrationModelRebuildPlanTest {
	@Test
	void snapshotsLossesAndRefusesBeforeExecution() {
		var losses = new ArrayList<>(List.of("index extra"));
		var plan = new MigrationModelRebuildPlan("sales", List.of("summary"), losses, List.of("unmanaged view"));
		losses.clear();
		assertEquals(List.of("index extra"), plan.losses());
		assertTrue(plan.describe("columns changed").contains("recreates views [summary]; loses [index extra]"));
		assertTrue(assertThrows(IllegalArgumentException.class, plan::requireAllowed).getMessage().contains("unmanaged view"));
	}

	@Test
	void emptyLossInventoryDoesNotPromiseCompletePreservation() {
		var plan = new MigrationModelRebuildPlan("sales", List.of(), List.of(), List.of());
		assertDoesNotThrow(plan::requireAllowed);
		assertTrue(plan.describe("kind changed").contains("nothing sqlapp knows of"));
	}
}
