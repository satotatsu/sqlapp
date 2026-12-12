/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Golden values of the stored migration fingerprints. They were computed with
 * the encoding that existed before it moved to the shared FingerprintBuilder;
 * they must never change, or stored plans and reports stop verifying.
 */
class MigrationFingerprintGoldenTest {

	static MigrationPlan plan() {
		return new MigrationPlan(true, 1L, 3L, 1, 2,
				List.of(new MigrationPlan.Entry(2, "add ü column", "V2__a.sql", 3, true, true, false, "sha256:aa"),
						new MigrationPlan.Entry(3, null, "V3__b.sql", 1, false, true, true, null)),
				List.of(new MigrationPlan.HistoryIssue(7, Status.values()[1])), null, null, List.of(5L), true, false,
				true, new MigrationPlan.DatabaseIdentity("PostgreSQL", "16.2", "sha256:bb"),
				List.of(new MigrationPlan.RepeatableEntry("R__view.sql", "src", 1, true, "c1", null)));
	}

	static MigrationExecutionFailure failure() {
		return new MigrationExecutionFailure(MigrationExecutionFailure.Phase.values()[0], 3L, "V3__b.sql", 2, 1, true,
				List.of(2L), "42000", 1064, MigrationExecutionFailure.RecoveryOutcome.values()[0],
				MigrationExecutionFailure.RecoveryOutcome.values()[0]);
	}

	@Test
	void planFingerprintsAreUnchanged() throws Exception {
		final MigrationPlan plan = plan();
		final Method withoutRepeatables = MigrationPlanArtifact.class.getDeclaredMethod("fingerprint", Long.class,
				MigrationPlan.class, boolean.class);
		withoutRepeatables.setAccessible(true);
		final String legacy = MigrationPlanArtifact.fingerprint(plan);
		final String current = MigrationPlanArtifact.fingerprint(1_700_000_000_000L, plan);
		final Object previous = withoutRepeatables.invoke(null, 1_700_000_000_000L, plan, false);
		assertEquals(PLAN_LEGACY, legacy);
		assertEquals(PLAN_CURRENT, current);
		assertEquals(PLAN_PREVIOUS, previous);
	}

	@Test
	void executionReportFingerprintsAreUnchanged() throws Exception {
		final MigrationPlan.DatabaseIdentity identity = plan().databaseIdentity();
		final String current = MigrationExecutionReport.fingerprint(3, 10L, 20L, false, true, identity, "sha256:cc",
				List.of(2L, 3L), List.of(2L), List.of("R__view.sql"), List.of(), failure());
		final Method withoutRepeatables = MigrationExecutionReport.class.getDeclaredMethod("fingerprint", int.class,
				long.class, long.class, boolean.class, boolean.class, MigrationPlan.DatabaseIdentity.class,
				String.class, List.class, List.class, List.class, List.class, MigrationExecutionFailure.class,
				boolean.class);
		withoutRepeatables.setAccessible(true);
		final Object previous = withoutRepeatables.invoke(null, 2, 10L, 20L, true, false, null, null, List.of(1L),
				List.of(), null, null, null, false);
		assertEquals(REPORT_CURRENT, current);
		assertEquals(REPORT_PREVIOUS, previous);
	}

	private static final String PLAN_LEGACY = "sha256:a74190208ddbb73229213789781b6bdfa4d3b6df74d3f0a79511b555cbbee807";
	private static final String PLAN_CURRENT = "sha256:7a0d210cb26781f901dbc3b70eaf59232099c269a489f3151c2273094bd266d6";
	private static final String PLAN_PREVIOUS = "sha256:bf00876dbaa537969df0fc5d40b3928a566052d7b4b797ecc80fc59929282d66";
	private static final String REPORT_CURRENT = "sha256:6b6a846623108e2c5d4c56ff9ad9dc13c38dfa4ecdc19bff7253ecafb223a726";
	private static final String REPORT_PREVIOUS = "sha256:fe70e0d3fbba77e5557070e19d4cf54ff09ea294b6cb8221ebfaf84d1ff5987a";
}
